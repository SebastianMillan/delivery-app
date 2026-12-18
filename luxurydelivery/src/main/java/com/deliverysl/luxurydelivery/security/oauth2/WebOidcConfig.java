package com.deliverysl.luxurydelivery.security.oauth2;

import com.deliverysl.luxurydelivery.security.jwt.refresh.RefreshTokenService;
import com.deliverysl.luxurydelivery.user.controller.BrowserSessionController;
import com.deliverysl.luxurydelivery.user.model.User;
import com.deliverysl.luxurydelivery.user.repository.UserRepository;
import com.deliverysl.luxurydelivery.user.service.AccessScopeService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.client.web.HttpSessionOAuth2AuthorizedClientRepository;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestCustomizers;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.oidc.IdTokenClaimNames;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.context.NullSecurityContextRepository;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter.ReferrerPolicy;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;

import java.net.URI;

import static jakarta.servlet.http.HttpServletResponse.SC_NO_CONTENT;
import static jakarta.servlet.http.HttpServletResponse.SC_SEE_OTHER;
import static jakarta.servlet.http.HttpServletResponse.SC_UNAUTHORIZED;

@Configuration(proxyBeanMethods = false)
@Profile("web-oidc")
@RequiredArgsConstructor
class WebOidcConfig {
    private static final String START_BASE = BrowserSessionController.PATH + "/oauth2/authorization";
    private static final String REGISTRATION = "keycloak";
    private static final String START = START_BASE + "/" + REGISTRATION;
    private static final String CALLBACK = "/api/login/oauth2/code/" + REGISTRATION;
    private static final String REDIRECT_URI = "http://localhost:8280" + CALLBACK;

    private final UserRepository users;
    private final AccessScopeService access;
    private final RefreshTokenService sessions;
    private final BrowserSessionController browserSessions;

    @Bean
    @Order(2)
    SecurityFilterChain webOidcFilterChain(HttpSecurity http,
                                          @Value("${app.auth.web.issuer}") String issuer,
                                          @Value("${app.auth.web.client-secret}") String secret,
                                          @Value("${app.auth.web.panel-origin:}") String panelOrigin) throws Exception {
        URI issuerUri = URI.create(issuer);
        Assert.isTrue("http".equals(issuerUri.getScheme())
                        && ("localhost".equals(issuerUri.getHost()) || "127.0.0.1".equals(issuerUri.getHost()))
                        && issuerUri.getRawUserInfo() == null && issuerUri.getRawQuery() == null
                        && issuerUri.getRawFragment() == null && issuerUri.getRawPath().matches("/realms/[a-zA-Z0-9_-]+"),
                "Web OIDC issuer must be a local Keycloak realm");
        Assert.hasText(secret, "Web OIDC client secret is required");

        boolean panel = !panelOrigin.isEmpty();
        Assert.isTrue(!panel || (panelOrigin.matches("http://(?:localhost|127\\.0\\.0\\.1):[1-9][0-9]{0,4}")
                        && URI.create(panelOrigin).getPort() <= 65535),
                "Web OIDC panel origin must be an HTTP loopback origin with an explicit port");
        String endpoints = issuer + "/protocol/openid-connect";
        var clients = new InMemoryClientRegistrationRepository(ClientRegistration.withRegistrationId(REGISTRATION)
                .clientId("delivery-web")
                .clientSecret(secret)
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri(panel ? panelOrigin + CALLBACK : REDIRECT_URI)
                .scope("openid")
                .issuerUri(issuer)
                .authorizationUri(endpoints + "/auth")
                .tokenUri(endpoints + "/token")
                .jwkSetUri(endpoints + "/certs")
                .build());
        var resolver = new DefaultOAuth2AuthorizationRequestResolver(clients, START_BASE);
        resolver.setAuthorizationRequestCustomizer(OAuth2AuthorizationRequestCustomizers.withPkce());

        var paths = PathPatternRequestMatcher.withDefaults();
        return http
                .securityMatcher(new OrRequestMatcher(paths.matcher(HttpMethod.GET, START),
                        paths.matcher(HttpMethod.GET, CALLBACK)))
                .authorizeHttpRequests(auth -> auth.anyRequest().permitAll())
                .requestCache(AbstractHttpConfigurer::disable)
                .securityContext(context -> context.securityContextRepository(new NullSecurityContextRepository()))
                .headers(headers -> headers.referrerPolicy(policy -> policy.policy(ReferrerPolicy.NO_REFERRER)))
                .oauth2Login(oidc -> oidc
                        .clientRegistrationRepository(clients)
                        .authorizedClientRepository(new HttpSessionOAuth2AuthorizedClientRepository())
                        .authorizationEndpoint(endpoint -> endpoint.authorizationRequestResolver(resolver)
                                .authorizationRequestRepository(new BrowserAuthorizationRequests()))
                        .loginPage(START)
                        .loginProcessingUrl(CALLBACK)
                        .successHandler((request, response, authentication) -> complete(request, response, authentication, panel))
                        .failureHandler((request, response, error) -> {
                            discardExchange(request, response);
                            finish(response, panel, false);
                        }))
                .build();
    }

    private void complete(HttpServletRequest request, HttpServletResponse response, Authentication authentication,
                          boolean panel) {
        discardExchange(request, response);
        if (!(authentication.getPrincipal() instanceof OidcUser identity)
                || !StringUtils.hasText(identity.getSubject())) {
            finish(response, panel, false);
            return;
        }

        User user;
        try {
            Long userId = users.findLinkedUserId(identity.getIdToken().getClaimAsString(IdTokenClaimNames.ISS),
                    identity.getSubject()).orElseThrow(() -> new AccessDeniedException("Unlinked external identity"));
            user = access.requireActiveAccount(userId);
        } catch (AccessDeniedException e) {
            finish(response, panel, false);
            return;
        }

        String previousToken = (String) request.getAttribute(BrowserAuthorizationRequests.PREVIOUS);
        var session = sessions.openBrowserSession(user);
        sessions.revokeBrowserSession(previousToken);
        response.addHeader(HttpHeaders.SET_COOKIE, browserSessions.sessionCookie(session).toString());
        finish(response, panel, true);
    }

    private static void finish(HttpServletResponse response, boolean panel, boolean signedIn) {
        if (panel) {
            response.setHeader(HttpHeaders.LOCATION, signedIn ? "/login?oidc=complete" : "/login?oidc=failed");
            response.setStatus(SC_SEE_OTHER);
        } else {
            response.setStatus(signedIn ? SC_NO_CONTENT : SC_UNAUTHORIZED);
        }
    }

    private static void discardExchange(HttpServletRequest request, HttpServletResponse response) {
        // The servlet session is only for the OIDC exchange, including the provider tokens.
        var transientSession = request.getSession(false);
        if (transientSession != null) {
            transientSession.invalidate();
        }
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
    }
}
