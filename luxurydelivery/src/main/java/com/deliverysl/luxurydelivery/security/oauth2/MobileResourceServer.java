package com.deliverysl.luxurydelivery.security.oauth2;

import com.deliverysl.luxurydelivery.user.controller.MeController;
import com.deliverysl.luxurydelivery.user.model.User;
import com.deliverysl.luxurydelivery.user.repository.UserRepository;
import com.deliverysl.luxurydelivery.user.service.AccessScopeService;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jwt.SignedJWT;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpMethod;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.oauth2.server.resource.web.DefaultBearerTokenResolver;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.stereotype.Component;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;

import java.text.ParseException;
import java.util.List;

@Component
@Profile("mobile-oidc")
public class MobileResourceServer {
    private final DefaultBearerTokenResolver bearerTokens = new DefaultBearerTokenResolver();
    private final UserRepository users;
    private final AccessScopeService access;
    private final JwtDecoder decoder;

    public MobileResourceServer(UserRepository users, AccessScopeService access,
                                @Value("${app.auth.mobile.issuer}") String issuer,
                                @Value("${app.auth.mobile.audience}") String audience,
                                @Value("${app.auth.mobile.jwk-set-uri}") String jwkSetUri) {
        Assert.hasText(issuer, "Mobile OIDC issuer is required");
        Assert.hasText(audience, "Mobile OIDC audience is required");
        this.users = users;
        this.access = access;
        NimbusJwtDecoder jwtDecoder = NimbusJwtDecoder.withJwkSetUri(jwkSetUri)
                .jwsAlgorithm(SignatureAlgorithm.RS256)
                .build();
        jwtDecoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                JwtValidators.createDefaultWithIssuer(issuer),
                new JwtClaimValidator<List<String>>(JwtClaimNames.AUD,
                        audiences -> audiences != null && audiences.contains(audience)),
                new JwtClaimValidator<String>(JwtClaimNames.SUB, StringUtils::hasText),
                new JwtClaimValidator<Object>(JwtClaimNames.EXP, expiry -> expiry != null)));
        this.decoder = jwtDecoder;
    }

    public void configure(HttpSecurity http, AuthenticationEntryPoint entryPoint) {
        http.oauth2ResourceServer(resource -> resource
                .authenticationEntryPoint(entryPoint)
                .bearerTokenResolver(this::resolveBearer)
                .jwt(jwt -> jwt.decoder(decoder).jwtAuthenticationConverter(this::authenticate)));
    }

    private String resolveBearer(HttpServletRequest request) {
        if (!HttpMethod.GET.matches(request.getMethod())
                || !request.getRequestURI().equals(request.getContextPath() + MeController.PATH)) {
            return null;
        }
        String token = bearerTokens.resolve(request);
        if (token == null) {
            return null;
        }
        try {
            // The unsigned header only routes the token; the selected filter must verify its signature.
            if (JWSAlgorithm.Family.HMAC_SHA.contains(SignedJWT.parse(token).getHeader().getAlgorithm())) {
                return null;
            }
        } catch (ParseException e) {
            throw new InvalidBearerTokenException("Malformed access token");
        }
        return token;
    }

    private UsernamePasswordAuthenticationToken authenticate(Jwt jwt) {
        User user;
        try {
            Long userId = users.findLinkedUserId(jwt.getClaimAsString(JwtClaimNames.ISS), jwt.getSubject())
                    .orElseThrow(() -> new InvalidBearerTokenException("Unlinked external identity"));
            user = access.requireActiveAccount(userId);
        } catch (AccessDeniedException e) {
            throw new InvalidBearerTokenException("Inactive local account");
        }
        return UsernamePasswordAuthenticationToken.authenticated(user, null, List.of());
    }
}
