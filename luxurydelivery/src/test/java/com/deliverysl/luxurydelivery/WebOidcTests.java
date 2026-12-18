package com.deliverysl.luxurydelivery;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@ActiveProfiles({"demo", "web-oidc"})
@SpringBootTest(properties = {
        "jwt.secret=local-test-signing-key-not-for-runtime",
        "spring.datasource.url=jdbc:h2:mem:web_oidc",
        "spring.jpa.show-sql=false",
        "app.auth.cookie-secure=true",
        "app.auth.web.client-secret=synthetic-web-secret"
})
@AutoConfigureMockMvc
@Transactional
class WebOidcTests {
    private static final String SESSION = "/auth/session";
    private static final String START = SESSION + "/oauth2/authorization/keycloak";
    private static final String CALLBACK = "/api/login/oauth2/code/keycloak";
    private static final String REDIRECT_URI = "http://localhost:8280" + CALLBACK;
    private static final String CLIENT = "delivery-web";
    private static final String SUBJECT = "synthetic-web-subject";
    private static final String REALM = "/realms/test";
    private static final String ENDPOINTS = REALM + "/protocol/openid-connect";
    private static final String BASIC = "Basic " + Base64.getEncoder()
            .encodeToString((CLIENT + ":synthetic-web-secret").getBytes(StandardCharsets.UTF_8));
    private static final Map<String, Grant> grants = new ConcurrentHashMap<>();

    private static HttpServer provider;
    private static RSAKey key;
    private static RSAKey otherKey;
    private static String issuer;

    @Autowired private JdbcTemplate jdbc;
    @Autowired private MockMvc mvc;
    @Autowired private JsonMapper json;

    @DynamicPropertySource
    static void sandbox(DynamicPropertyRegistry registry) throws Exception {
        if (provider == null) {
            key = new RSAKeyGenerator(2048).keyID("test").generate();
            otherKey = new RSAKeyGenerator(2048).keyID(key.getKeyID()).generate();
            provider = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            issuer = "http://127.0.0.1:" + provider.getAddress().getPort() + REALM;
            provider.createContext(ENDPOINTS + "/certs",
                    exchange -> reply(exchange, 200, new JWKSet(key.toPublicJWK()).toString()));
            provider.createContext(ENDPOINTS + "/token", WebOidcTests::exchangeCode);
            provider.start();
        }
        registry.add("app.auth.web.issuer", () -> issuer);
    }

    @AfterAll
    static void stopSandbox() {
        if (provider != null) {
            provider.stop(0);
        }
    }

    @Test
    void linkedLoginRestoresLocalScopeAndRevokesSessions() throws Exception {
        link(issuer, SUBJECT, 101);
        var old = mvc.perform(post(SESSION + "/login").header("X-Session-Request", "1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"demo.admin","password":"SoloDemo24!"}
                                """))
                .andExpect(status().isOk()).andReturn().getResponse().getCookie("luxury_session");
        var flow = start(old);
        Cookie first = success(flow);
        assertTrue(flow.session().isInvalid());
        rejected(mvc.perform(get(REDIRECT_URI).param("state", flow.query().get("state")).param("code", "replayed")));
        refresh(old).andExpect(status().isUnauthorized());
        String oldAccess = access(first);
        Cookie current = success(start(first));
        refresh(first).andExpect(status().isUnauthorized());
        authGet("/api/v1/me", oldAccess).andExpect(status().isUnauthorized());

        mvc.perform(get("/api/v1/me").cookie(current)).andExpect(status().isUnauthorized());
        mvc.perform(post(SESSION + "/refresh").cookie(current)).andExpect(status().isNotFound());
        mvc.perform(post(SESSION + "/refresh").cookie(current)
                        .header(HttpHeaders.ORIGIN, "http://untrusted.example").header("X-Session-Request", "1"))
                .andExpect(status().isForbidden());

        String access = access(current);
        authGet("/api/v1/me", access).andExpect(status().isOk())
                .andExpect(jsonPath("$.userId").value("101"))
                .andExpect(jsonPath("$.globalRoles.length()").value(1))
                .andExpect(jsonPath("$.globalRoles[0]").value("CLIENT"));
        authGet("/admin/catalog/product/101", access).andExpect(status().isForbidden());
        mvc.perform(post(SESSION + "/logout").cookie(current).header("X-Session-Request", "1"))
                .andExpect(status().isNoContent())
                .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("Max-Age=0")));
        refresh(current).andExpect(status().isUnauthorized());
        authGet("/api/v1/me", access).andExpect(status().isUnauthorized());
    }

    @Test
    void rejectsUnlinkedAndInactiveAccounts() throws Exception {
        jdbc.update("update usuario set email = ? where id = 101", "sandbox.user@example.invalid");
        link(issuer + "-other", SUBJECT, 101);
        link(issuer, SUBJECT + "-other", 101);
        rejected(callback(start(), "valid"));
        link(issuer, SUBJECT, 101);
        jdbc.update("update usuario set active = false where id = 101");
        rejected(callback(start(), "valid"));
    }

    @Test
    void rejectsMissingOrMismatchedStateBeforeTokenExchange() throws Exception {
        var flow = start();
        String code = issue(flow, "valid");
        try {
            rejected(mvc.perform(get(REDIRECT_URI).param("state", flow.query().get("state")).param("code", code)));
            rejected(mvc.perform(get(REDIRECT_URI).session(flow.session()).param("state", "unmatched").param("code", code)));
            assertTrue(grants.containsKey(code));
        } finally {
            grants.remove(code);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"issuer", "audience", "nonce", "signature", "expired"})
    void rejectsInvalidIdTokens(String invalidClaim) throws Exception {
        link(issuer, SUBJECT, 101);
        // Even a link for the issuer in the rejected token cannot make that token trusted.
        link(issuer + "-other", SUBJECT, 101);
        rejected(callback(start(), invalidClaim));
    }

    @Nested
    @TestPropertySource(properties = {
            "app.auth.web.panel-origin=http://localhost:8413",
            "spring.datasource.url=jdbc:h2:mem:web_oidc_panel"
    })
    class Panel {
        @BeforeEach
        void usePanelContext(@Autowired MockMvc panelMvc, @Autowired JdbcTemplate panelJdbc,
                             @Autowired JsonMapper panelJson) {
            mvc = panelMvc;
            jdbc = panelJdbc;
            json = panelJson;
        }

        @Test
        void optsIntoFixedSameOriginReturnsWithoutLeakingProviderDetails() throws Exception {
            String redirect = "http://localhost:8413" + CALLBACK;
            callback(startAt(redirect), "valid").andExpect(status().isSeeOther())
                    .andExpect(header().string(HttpHeaders.LOCATION, "/login?oidc=failed"))
                    .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                    .andExpect(header().string("Referrer-Policy", "no-referrer"))
                    .andExpect(cookie().doesNotExist("luxury_session"))
                    .andExpect(content().string(""));

            link(issuer, SUBJECT, 101);
            var cookie = callback(startAt(redirect), "valid").andExpect(status().isSeeOther())
                    .andExpect(header().string(HttpHeaders.LOCATION, "/login?oidc=complete"))
                    .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                    .andExpect(header().string("Referrer-Policy", "no-referrer"))
                    .andExpect(content().string(""))
                    .andReturn().getResponse().getCookie("luxury_session");
            assertNotNull(cookie);
            authGet("/api/v1/me", access(cookie)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.globalRoles[0]").value("CLIENT"));
        }
    }

    private Flow start(Cookie... cookies) throws Exception {
        return startAt(REDIRECT_URI, cookies);
    }

    private Flow startAt(String expectedRedirect, Cookie... cookies) throws Exception {
        var request = get(START).param("redirect_uri", "http://untrusted.example/callback")
                .header("X-Forwarded-Host", "untrusted.example");
        if (cookies.length > 0) {
            request.cookie(cookies);
        }
        var result = mvc.perform(request).andExpect(status().isFound()).andReturn();
        URI target = URI.create(result.getResponse().getRedirectedUrl());
        for (Cookie cookie : cookies) {
            assertFalse(target.toString().contains(cookie.getValue()));
        }
        assertEquals(issuer + "/protocol/openid-connect/auth", target.toString().split("\\?", 2)[0]);
        var query = parameters(target.getRawQuery());
        assertEquals(CLIENT, query.get("client_id"));
        assertEquals(expectedRedirect, query.get("redirect_uri"));
        assertEquals("S256", query.get("code_challenge_method"));
        assertEquals("openid", query.get("scope"));
        assertNotNull(query.get("nonce"));
        assertNotNull(query.get("state"));
        return new Flow((MockHttpSession) result.getRequest().getSession(false), query);
    }

    private Cookie success(Flow flow) throws Exception {
        return callback(flow, "valid").andExpect(status().isNoContent())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(header().string(HttpHeaders.SET_COOKIE, allOf(containsString("HttpOnly"),
                        containsString("Secure"), containsString("SameSite=Strict"), containsString("Path=" + SESSION))))
                .andExpect(header().doesNotExist(HttpHeaders.LOCATION))
                .andExpect(content().string(""))
                .andReturn().getResponse().getCookie("luxury_session");
    }

    private ResultActions callback(Flow flow, String token) throws Exception {
        String code = issue(flow, token);
        try {
            return mvc.perform(get(flow.query().get("redirect_uri")).session(flow.session())
                    .param("state", flow.query().get("state")).param("code", code)
                    .param("returnUrl", "https://untrusted.example")
                    .header("Forwarded", "host=untrusted.example;proto=https"));
        } finally {
            assertNull(grants.remove(code), "The callback should reach the synthetic token endpoint");
        }
    }

    private void rejected(ResultActions result) throws Exception {
        result.andExpect(status().isUnauthorized())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(cookie().doesNotExist("luxury_session"))
                .andExpect(header().doesNotExist(HttpHeaders.LOCATION));
    }

    private ResultActions refresh(Cookie cookie) throws Exception {
        return mvc.perform(post(SESSION + "/refresh").cookie(cookie).header("X-Session-Request", "1"));
    }

    private String access(Cookie cookie) throws Exception {
        var response = refresh(cookie).andExpect(status().isOk())
                .andExpect(jsonPath("$.profile.username").value("demo.catalogo"))
                .andExpect(jsonPath("$.profile.roles.length()").value(1))
                .andExpect(jsonPath("$.profile.roles[0]").value("CLIENT"))
                .andExpect(jsonPath("$.refreshToken").doesNotExist())
                .andReturn().getResponse();
        return json.readTree(response.getContentAsString()).get("accessToken").asText();
    }

    private ResultActions authGet(String path, String token) throws Exception {
        return mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, "Bearer " + token));
    }

    private void link(String tokenIssuer, String subject, long userId) {
        jdbc.update("insert into external_identity (id, issuer, subject, user_id) values (?, ?, ?, ?)",
                UUID.randomUUID(), tokenIssuer, subject, userId);
    }

    private static String issue(Flow flow, String token) throws Exception {
        var now = Instant.now();
        var claims = new JWTClaimsSet.Builder()
                .issuer("issuer".equals(token) ? issuer + "-other" : issuer)
                .audience("audience".equals(token) ? "delivery-customer" : CLIENT)
                .subject(SUBJECT)
                .claim("nonce", "nonce".equals(token) ? "unmatched" : flow.query().get("nonce"))
                .claim("email", "sandbox.user@example.invalid")
                .claim("email_verified", true)
                .claim("realm_access", Map.of("roles", List.of("ADMIN", "RIDER")))
                .issueTime(Date.from(now.minusSeconds(180)))
                .expirationTime(Date.from(now.plusSeconds("expired".equals(token) ? -120 : 120)))
                .build();
        var id = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.getKeyID()).build(), claims);
        id.sign(new RSASSASigner("signature".equals(token) ? otherKey : key));
        String code = UUID.randomUUID().toString();
        grants.put(code, new Grant(flow.query().get("redirect_uri"), flow.query().get("code_challenge"), id.serialize()));
        return code;
    }

    private static void exchangeCode(HttpExchange exchange) throws IOException {
        var form = parameters(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        Grant grant = form.containsKey("code") ? grants.remove(form.get("code")) : null;
        if (!"POST".equals(exchange.getRequestMethod()) || !BASIC.equals(exchange.getRequestHeaders().getFirst("Authorization"))
                || grant == null || !grant.redirectUri().equals(form.get("redirect_uri"))
                || !grant.challenge().equals(challenge(form.getOrDefault("code_verifier", "")))) {
            reply(exchange, 400, "{\"error\":\"invalid_grant\"}");
            return;
        }
        reply(exchange, 200, """
                {"access_token":"synthetic-provider-access","token_type":"Bearer","expires_in":120,"id_token":"%s"}
                """.formatted(grant.idToken()));
    }

    private static String challenge(String verifier) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(hash);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Map<String, String> parameters(String encoded) {
        Map<String, String> result = new HashMap<>();
        for (String parameter : encoded.split("&")) {
            String[] pair = parameter.split("=", 2);
            if (pair.length == 2) {
                result.put(URLDecoder.decode(pair[0], StandardCharsets.UTF_8),
                        URLDecoder.decode(pair[1], StandardCharsets.UTF_8));
            }
        }
        return result;
    }

    private static void reply(HttpExchange exchange, int status, String body) throws IOException {
        try (exchange) {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    private record Flow(MockHttpSession session, Map<String, String> query) {}

    private record Grant(String redirectUri, String challenge, String idToken) {}
}
