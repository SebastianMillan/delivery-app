package com.deliverysl.luxurydelivery.user.controller;

import com.deliverysl.luxurydelivery.security.jwt.access.JwtProvider;
import com.deliverysl.luxurydelivery.security.jwt.refresh.RefreshToken;
import com.deliverysl.luxurydelivery.security.jwt.refresh.RefreshTokenService;
import com.deliverysl.luxurydelivery.user.dto.LoginRequest;
import com.deliverysl.luxurydelivery.user.model.Client;
import com.deliverysl.luxurydelivery.user.model.User;
import com.deliverysl.luxurydelivery.user.model.UserRole;
import com.deliverysl.luxurydelivery.user.service.AuthenticationService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Set;

@RestController
@RequiredArgsConstructor
@RequestMapping(path = BrowserSessionController.PATH, headers = "X-Session-Request=1")
public class BrowserSessionController {

    public static final String PATH = "/auth/session";
    public static final String COOKIE = "luxury_session";

    private final AuthenticationService authentication;
    private final RefreshTokenService sessions;
    private final JwtProvider jwtProvider;

    @Value("${app.auth.cookie-secure:true}")
    private boolean secureCookie;

    @PostMapping("/login")
    public ResponseEntity<BrowserSession> login(@Valid @RequestBody LoginRequest credentials,
                                                @CookieValue(name = COOKIE, required = false) String previousToken) {
        return startSession(authentication.authenticate(credentials), previousToken);
    }

    @PostMapping("/customer/login")
    public ResponseEntity<BrowserSession> loginCustomer(
            @Valid @RequestBody LoginRequest credentials,
            @CookieValue(name = COOKIE, required = false) String previousToken) {
        User user = authentication.authenticate(credentials);
        if (!(user instanceof Client) || !user.getRoles().contains(UserRole.CLIENT)) {
            throw new BadCredentialsException("Customer account required");
        }
        return startSession(user, previousToken);
    }

    private ResponseEntity<BrowserSession> startSession(User user, String previousToken) {
        RefreshToken session = sessions.openBrowserSession(user);
        sessions.revokeBrowserSession(previousToken);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header(HttpHeaders.SET_COOKIE, sessionCookie(session).toString())
                .body(response(session));
    }

    @PostMapping("/refresh")
    public ResponseEntity<BrowserSession> refresh(@CookieValue(name = COOKIE, required = false) String token) {
        RefreshToken session = sessions.findBrowserSession(token)
                .filter(entry -> entry.getExpiryDate().isAfter(Instant.now()))
                .filter(entry -> {
                    User user = entry.getUser();
                    return user.isEnabled() && user.isAccountNonLocked() && user.isAccountNonExpired()
                            && user.isCredentialsNonExpired();
                })
                .orElseThrow(() -> new BadCredentialsException("Browser session expired"));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(response(session));
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout(@CookieValue(name = COOKIE, required = false) String token) {
        sessions.revokeBrowserSession(token);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore())
                .header(HttpHeaders.SET_COOKIE, sessionCookie("").maxAge(Duration.ZERO).build().toString())
                .build();
    }

    @ExceptionHandler(AuthenticationException.class)
    public ResponseEntity<ProblemDetail> unauthorized() {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).cacheControl(CacheControl.noStore())
                .body(ProblemDetail.forStatus(HttpStatus.UNAUTHORIZED));
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class})
    public ResponseEntity<ProblemDetail> invalidCredentialsRequest() {
        return ResponseEntity.badRequest().cacheControl(CacheControl.noStore())
                .body(ProblemDetail.forStatus(HttpStatus.BAD_REQUEST));
    }

    private BrowserSession response(RefreshToken session) {
        User user = session.getUser();
        var access = jwtProvider.generateSessionToken(user, session.getId(), session.getExpiryDate());
        return new BrowserSession(access.token(), access.expiresAt(),
                new Profile(user.getUsername(), (user.getName() + " " + user.getSurnames()).strip(),
                        user.getEmail(), user.getRoles(), user.getCreatedAt()));
    }

    public ResponseCookie sessionCookie(RefreshToken session) {
        return sessionCookie(session.getToken()).build();
    }

    private ResponseCookie.ResponseCookieBuilder sessionCookie(String value) {
        return ResponseCookie.from(COOKIE, value).httpOnly(true).secure(secureCookie)
                .sameSite("Strict").path(PATH);
    }

    public record BrowserSession(String accessToken, Instant expiresAt, Profile profile) {}

    public record Profile(String username, String fullName, String email, Set<UserRole> roles, LocalDateTime createdAt) {}
}
