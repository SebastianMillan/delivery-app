package com.deliverysl.luxurydelivery.security.jwt.access;

import com.deliverysl.luxurydelivery.user.model.User;
import io.jsonwebtoken.*;
import io.jsonwebtoken.security.Keys;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.time.LocalDateTime;
import java.time.Instant;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.Date;

@Service
public class JwtProvider {

    public static final String TOKEN_TYPE = "JWT";
    public static final String TOKEN_HEADER = "Authorization";
    public static final String TOKEN_PREFIX = "Bearer ";

    @Value("${jwt.secret}")
    private String jwtSecret;

    @Value("${jwt.duration}")
    private int jwtLifeInDays;
    //private int jwtLifeInMinutes;

    private JwtParser jwtParser;

    private SecretKey secretKey;

    @PostConstruct
    public void init() {
        secretKey = Keys.hmacShaKeyFor(jwtSecret.getBytes());
        jwtParser = Jwts.parser()
                .verifyWith(secretKey)
                .build();
    }


    public String generateToken(User user) {
        Date tokenExpirationDateTime =
                Date.from(
                        LocalDateTime
                                .now()
                                .plusDays(jwtLifeInDays)
                                .atZone(ZoneId.systemDefault())
                                .toInstant()
                );

        return tokenFor(user)
                .expiration(tokenExpirationDateTime)
                .signWith(secretKey)
                .compact();
    }

    public SessionAccess generateSessionToken(User user, long sessionId, Instant sessionExpiresAt) {
        Instant expiresAt = Instant.now().plus(15, ChronoUnit.MINUTES);
        Instant expiry = expiresAt.isBefore(sessionExpiresAt) ? expiresAt : sessionExpiresAt;
        String token = tokenFor(user)
                .claim("sid", sessionId)
                .expiration(Date.from(expiry))
                .signWith(secretKey)
                .compact();
        return new SessionAccess(token, expiry);
    }

    private JwtBuilder tokenFor(User user) {
        return Jwts.builder()
                .header().type(TOKEN_TYPE).and()
                .subject(user.getId().toString())
                .issuedAt(new Date());
    }

    public AccessIdentity readAccessToken(String token) {
        try {
            Claims claims = jwtParser.parseSignedClaims(token).getPayload();
            return new AccessIdentity(Long.parseLong(claims.getSubject()), claims.get("sid", Long.class));
        } catch (JwtException | IllegalArgumentException ex) {
            throw new JwtTokenException("Access token is invalid or expired");
        }
    }

    public record AccessIdentity(long userId, Long sessionId) {}

    public record SessionAccess(String token, Instant expiresAt) {}
}
