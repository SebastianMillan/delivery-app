package com.deliverysl.luxurydelivery;

import com.deliverysl.luxurydelivery.security.jwt.access.JwtProvider;
import com.deliverysl.luxurydelivery.user.controller.MeController;
import com.deliverysl.luxurydelivery.user.repository.UserRepository;
import com.deliverysl.luxurydelivery.user.service.AccessScopeService;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.deliverysl.luxurydelivery.user.model.AccessRole.KITCHEN;
import static com.deliverysl.luxurydelivery.user.model.AccessRole.RIDER;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@ActiveProfiles({"demo", "mobile-oidc"})
@SpringBootTest(properties = {
        "jwt.secret=local-test-signing-key-not-for-runtime",
        "spring.datasource.url=jdbc:h2:mem:mobile_oidc",
        "spring.jpa.show-sql=false",
        "app.auth.mobile.issuer=http://localhost:8180/realms/delivery-sandbox",
        "app.auth.mobile.audience=delivery-api-sandbox"
})
@AutoConfigureMockMvc
@Transactional
class MobileOidcTests {
    private static final String ISSUER = "http://localhost:8180/realms/delivery-sandbox";
    private static final String AUDIENCE = "delivery-api-sandbox";
    private static final String SUBJECT = "b9ffeef1-97ad-450f-8bf5-ef6b87ffe6b4";
    private static final String KITCHEN_SCOPE = """
            {"userId":"103","globalRoles":[],"permissions":[],"memberships":[
              {"restaurantId":"101","roles":["KITCHEN"],"permissions":["orders:kitchen","orders:read"]}
            ]}
            """;

    private static RSAKey key;
    private static HttpServer jwks;

    @Autowired private JdbcTemplate jdbc;
    @Autowired private MockMvc mvc;
    @Autowired private AccessScopeService access;
    @Autowired private JwtProvider legacyJwt;
    @Autowired private UserRepository users;

    @DynamicPropertySource
    static void sandboxKeys(DynamicPropertyRegistry registry) throws Exception {
        key = new RSAKeyGenerator(2048).keyID("sandbox-test-key").generate();
        byte[] publicKeys = new JWKSet(key.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);
        jwks = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        jwks.createContext("/realms/delivery-sandbox/protocol/openid-connect/certs", exchange -> {
            try (exchange) {
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, publicKeys.length);
                exchange.getResponseBody().write(publicKeys);
            }
        });
        jwks.start();
        registry.add("app.auth.mobile.jwk-set-uri",
                () -> "http://127.0.0.1:" + jwks.getAddress().getPort() + "/realms/delivery-sandbox/protocol/openid-connect/certs");
    }

    @AfterAll
    static void stopJwks() {
        if (jwks != null) {
            jwks.stop(0);
        }
    }

    @Test
    void mobileAndLegacyTokensUseTheSameMeContract() throws Exception {
        link(ISSUER, SUBJECT, 103);
        String customerApp = mobileToken("delivery-customer");
        String riderApp = mobileToken("delivery-rider");
        String legacy = legacyJwt.generateToken(users.findById(103L).orElseThrow());
        for (String token : List.of(customerApp, riderApp, legacy)) {
            me(token).andExpect(status().isOk())
                    .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                    .andExpect(content().json(KITCHEN_SCOPE, JsonCompareMode.STRICT));
        }
        mvc.perform(get("/orders/201").header(HttpHeaders.AUTHORIZATION, "Bearer " + legacy))
                .andExpect(status().isOk());
        mvc.perform(get("/orders/201").header(HttpHeaders.AUTHORIZATION, "Bearer " + customerApp))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void rejectsWrongIssuerAudienceSignatureAndExpiry() throws Exception {
        link(ISSUER, SUBJECT, 103);
        Date expiry = Date.from(Instant.now().plusSeconds(120));
        for (String issuer : List.of("http://localhost:8181/realms/delivery-sandbox", ISSUER + "/")) {
            link(issuer, SUBJECT, 103);
            unauthorized(token(issuer, AUDIENCE, SUBJECT, expiry, "delivery-customer", key));
        }
        // The mobile ID token is for its client, not the resource server.
        unauthorized(token(ISSUER, "delivery-customer", SUBJECT, expiry, "delivery-customer", key));
        unauthorized(token(ISSUER, null, SUBJECT, expiry, "delivery-web", key));
        unauthorized(token(ISSUER, AUDIENCE, SUBJECT, Date.from(Instant.now().minusSeconds(120)), "delivery-rider", key));
        unauthorized(token(ISSUER, AUDIENCE, SUBJECT, null, "delivery-rider", key));
        RSAKey otherKey = new RSAKeyGenerator(2048).keyID(key.getKeyID()).generate();
        unauthorized(token(ISSUER, AUDIENCE, SUBJECT, expiry, "delivery-customer", otherKey));
        unauthorized("malformed");
    }

    @Test
    void rejectsUnlinkedIdentityEvenWithLocalEmailOrTheSameSubjectAtAnotherIssuer() throws Exception {
        String token = mobileToken("delivery-customer");
        jdbc.update("update usuario set email = ? where id = 103", "sandbox.user@example.invalid");
        link(ISSUER + "/another", SUBJECT, 103);
        link(ISSUER, SUBJECT.toUpperCase(java.util.Locale.ROOT), 103);
        unauthorized(token);
        unauthorized(token(ISSUER, AUDIENCE, null, Date.from(Instant.now().plusSeconds(120)), "delivery-customer", key));
    }

    @Test
    void removingGrantsLinkOrAccountAccessTakesEffectWithTheSameToken() throws Exception {
        link(ISSUER, SUBJECT, 103);
        var invitation = access.issueInvitation(102L, 103L, null, RIDER);
        access.acceptInvitation(103L, invitation.id(), invitation.token());
        String token = mobileToken("delivery-rider");
        me(token).andExpect(status().isOk())
                .andExpect(jsonPath("$.globalRoles[0]").value("RIDER"))
                .andExpect(jsonPath("$.memberships[0].roles[0]").value("KITCHEN"));

        access.revokeRider(102L, 103L);
        access.revokeMembership(102L, 103L, 101L, KITCHEN);
        me(token).andExpect(status().isOk())
                .andExpect(content().json("""
                        {"userId":"103","globalRoles":[],"permissions":[],"memberships":[]}
                        """, JsonCompareMode.STRICT));

        jdbc.update("delete from external_identity where issuer = ? and subject = ?", ISSUER, SUBJECT);
        unauthorized(token);

        link(ISSUER, SUBJECT, 104);
        jdbc.update("update usuario set active = false where id = 104");
        unauthorized(token);
    }

    private void link(String issuer, String subject, long userId) {
        jdbc.update("insert into external_identity (id, issuer, subject, user_id) values (?, ?, ?, ?)",
                UUID.randomUUID(), issuer, subject, userId);
    }

    private String mobileToken(String client) throws Exception {
        return token(ISSUER, AUDIENCE, SUBJECT, Date.from(Instant.now().plusSeconds(120)), client, key);
    }

    private String token(String issuer, String audience, String subject, Date expiry, String client, RSAKey signingKey)
            throws Exception {
        var claims = new JWTClaimsSet.Builder().issuer(issuer).audience(audience).subject(subject)
                .issueTime(Date.from(Instant.now())).expirationTime(expiry)
                .claim("azp", client).claim("email", "sandbox.user@example.invalid")
                .claim("realm_access", Map.of("roles", List.of("PLATFORM_ADMIN", "RIDER"))).build();
        var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256)
                .type(JOSEObjectType.JWT).keyID(signingKey.getKeyID()).build(), claims);
        jwt.sign(new RSASSASigner(signingKey));
        return jwt.serialize();
    }

    private ResultActions me(String token) throws Exception {
        return mvc.perform(get(MeController.PATH).header(HttpHeaders.AUTHORIZATION, "Bearer " + token));
    }

    private void unauthorized(String token) throws Exception {
        me(token).andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("auth.session-required"));
    }
}
