package com.deliverysl.luxurydelivery.security.jwt.refresh;

import com.deliverysl.luxurydelivery.security.jwt.access.JwtProvider;
import com.deliverysl.luxurydelivery.user.dto.JwtUserResponse;
import com.deliverysl.luxurydelivery.user.mapper.UserMapper;
import com.deliverysl.luxurydelivery.user.model.User;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Transactional
public class RefreshTokenService {

    private static final String BROWSER_TOKEN_PREFIX = "web.";
    private final RefreshTokenRepository refreshTokenRepository;
    private final JwtProvider jwtProvider;
    private final UserMapper userMapper;
    private final EntityManager entityManager;

    @Value("${jwt.refresh.duration}")
    private int durationInMinutes;

    public JwtUserResponse refreshToken(RefreshTokenRequest refreshTokenRequest){
        String refreshToken = refreshTokenRequest.refreshToken();
        if (isBrowserToken(refreshToken)) {
            throw new RefreshTokenException("Invalid refresh token");
        }
        return findByToken(refreshToken)
                .map(this::verify)
                .map(RefreshToken::getUser)
                .map(user -> {
                    deleteByUser(user);
                    refreshTokenRepository.flush();
                    return createRefreshAndResponse(user);
                }).orElseThrow(() -> new RefreshTokenException("Refresh token not found"));
    }

    public Optional<RefreshToken> findByToken(String token) {
        return refreshTokenRepository.findByToken(token);
    }

    public RefreshToken openBrowserSession(User user) {
        return replaceSession(user, BROWSER_TOKEN_PREFIX);
    }

    public Optional<RefreshToken> findBrowserSession(String token) {
        return isBrowserToken(token) ? findByToken(token) : Optional.empty();
    }

    @Transactional(readOnly = true)
    public RefreshToken requireActiveBrowserSession(String token) {
        return findBrowserSession(token)
                .filter(session -> session.getExpiryDate().isAfter(Instant.now()))
                .filter(session -> {
                    User user = session.getUser();
                    return user.isEnabled() && user.isAccountNonLocked() && user.isAccountNonExpired()
                            && user.isCredentialsNonExpired();
                })
                .orElseThrow(() -> new BadCredentialsException("Browser session expired"));
    }

    public JwtUserResponse replaceWithJwt(User user) {
        RefreshToken session = replaceSession(user, "");
        return userMapper.toJwtResponseDto(session.getUser(), jwtProvider.generateToken(session.getUser()), session.getToken());
    }

    private RefreshToken replaceSession(User user, String prefix) {
        User lockedUser = entityManager.find(User.class, user.getId(), LockModeType.PESSIMISTIC_WRITE);
        deleteByUser(lockedUser);
        refreshTokenRepository.flush();
        return createRefreshToken(lockedUser, prefix);
    }

    public void revokeBrowserSession(String token) {
        if (isBrowserToken(token)) {
            refreshTokenRepository.revoke(token);
        }
    }

    private boolean isBrowserToken(String token) {
        return token != null && token.startsWith(BROWSER_TOKEN_PREFIX);
    }

    private RefreshToken createRefreshToken(User user, String prefix) {
        RefreshToken newRefreshToken = new RefreshToken();
        newRefreshToken.setUser(user);
        newRefreshToken.setToken(prefix + UUID.randomUUID());
        newRefreshToken.setExpiryDate(Instant.now().plusSeconds(durationInMinutes * 60));
        newRefreshToken.setCreatedAt(Instant.now());
        return refreshTokenRepository.save(newRefreshToken);
    }

    public JwtUserResponse createRefreshAndResponse(User user){
        String token = jwtProvider.generateToken(user);
        return userMapper.toJwtResponseDto(user, token, createRefreshToken(user, "").getToken());
    }

    public RefreshToken verify(RefreshToken refreshToken) {
        if (refreshToken.getExpiryDate().compareTo(Instant.now()) < 0) {
            refreshTokenRepository.delete(refreshToken);
            throw new RefreshTokenException("Session expired");
        }
        return refreshToken;
    }

    public int deleteByUser(User user) {
        return refreshTokenRepository.deleteByUser(user);
    }
}
