package com.deliverysl.luxurydelivery.security.jwt.access;

import com.deliverysl.luxurydelivery.security.jwt.refresh.RefreshTokenRepository;
import com.deliverysl.luxurydelivery.user.exception.UserNotFoundException;
import com.deliverysl.luxurydelivery.user.model.User;
import com.deliverysl.luxurydelivery.user.service.UserService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetails;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerExceptionResolver;

import java.io.IOException;
import java.time.Instant;

@Component
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private final UserService userService;
    private final JwtProvider jwtProvider;
    private final RefreshTokenRepository sessions;
    private final HandlerExceptionResolver resolver;
    private final WebAuthenticationDetailsSource webAuthenticationDetailsSource = new WebAuthenticationDetailsSource();

    public JwtAuthenticationFilter(UserService userService,
                                   JwtProvider jwtProvider,
                                   RefreshTokenRepository sessions,
                                   @Qualifier("handlerExceptionResolver") HandlerExceptionResolver resolver) {
        this.userService = userService;
        this.jwtProvider = jwtProvider;
        this.sessions = sessions;
        this.resolver = resolver;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain) throws ServletException, IOException {
        try {
            String token = getJwtTokenFromRequest(request);
            if (StringUtils.hasText(token) && SecurityContextHolder.getContext().getAuthentication() == null) {
                var identity = jwtProvider.readAccessToken(token);
                if (identity.sessionId() != null
                        && !sessions.existsByIdAndUserIdAndExpiryDateAfter(identity.sessionId(), identity.userId(), Instant.now())) {
                    throw new JwtTokenException("Session is no longer active");
                }
                User user = userService.findByIdOrThrow(identity.userId());
                if (!user.isEnabled() || !user.isAccountNonLocked() || !user.isAccountNonExpired()
                        || !user.isCredentialsNonExpired()) {
                    throw new JwtTokenException("Account is no longer active");
                }
                UsernamePasswordAuthenticationToken authentication =
                        new UsernamePasswordAuthenticationToken(
                                user,
                                null,
                                user.getAuthorities()
                        );
                authentication.setDetails(webAuthenticationDetailsSource.buildDetails(request));
                SecurityContextHolder.getContext().setAuthentication(authentication);

            }
            filterChain.doFilter(request, response);
        } catch (JwtTokenException | UserNotFoundException ex) {
            resolver.resolveException(request, response, null, new JwtTokenException("Session is no longer active"));
        }
    }

    private String getJwtTokenFromRequest(HttpServletRequest request) {
        String bearerToken = request.getHeader(JwtProvider.TOKEN_HEADER);
        if (StringUtils.hasText(bearerToken) && bearerToken.startsWith(JwtProvider.TOKEN_PREFIX)) {
            return bearerToken.substring(JwtProvider.TOKEN_PREFIX.length());
        }
        return null;
    }
}
