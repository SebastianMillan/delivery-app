package com.deliverysl.luxurydelivery;

import com.deliverysl.luxurydelivery.user.model.AccessPermission;
import com.deliverysl.luxurydelivery.user.repository.UserRepository;
import com.deliverysl.luxurydelivery.user.service.AccessScopeService;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

import static com.deliverysl.luxurydelivery.user.model.AccessRole.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.matchesPattern;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@ActiveProfiles("demo")
@SpringBootTest(properties = {"jwt.secret=local-test-signing-key-not-for-runtime", "spring.jpa.show-sql=false"})
@AutoConfigureMockMvc
@Transactional
class AccessScopeTests {
    private static final long PLATFORM = 102L;
    private static final long FIRST_SITE = 101L;
    private static final long SECOND_SITE = 102L;
    private static final long FIRST_KITCHEN = 103L;
    private static final long SECOND_KITCHEN = 104L;
    private static final long CUSTOMER = 101L;
    private static final long RIDER_ID = 105L;
    private static final String ME = "/api/v1/me";

    @Autowired private AccessScopeService access;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private EntityManager entityManager;
    @Autowired private MockMvc mvc;
    @Autowired private JsonMapper json;
    @Autowired private UserRepository users;
    @Autowired private PasswordEncoder passwords;

    @Test
    void meUsesTheContractAndRequiresASession() throws Exception {
        for (String token : new String[]{"", "Bearer invalid"}) {
            mvc.perform(get(ME).header(HttpHeaders.AUTHORIZATION, token))
                    .andExpect(status().isUnauthorized())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                    .andExpect(jsonPath("$.code").value("auth.session-required"))
                    .andExpect(jsonPath("$.traceId", matchesPattern("[0-9a-f]{32}")));
        }

        mvc.perform(get(ME).header(HttpHeaders.AUTHORIZATION, login("demo.cocina")))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(content().json("""
                        {"userId":"103","globalRoles":[],"permissions":[],"memberships":[
                          {"restaurantId":"101","roles":["KITCHEN"],"permissions":["orders:kitchen","orders:read"]}
                        ]}
                        """, JsonCompareMode.STRICT));
        mvc.perform(get(ME).header(HttpHeaders.AUTHORIZATION, login("demo.admin")))
                .andExpect(content().json("""
                        {"userId":"102","globalRoles":["PLATFORM_ADMIN"],"permissions":["platform:admin"],"memberships":[]}
                        """, JsonCompareMode.STRICT));
        assertThat(access.resolve(4L).memberships().getFirst().roles()).containsExactly(KITCHEN);
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void revocationStopsAnAlreadyAuthenticatedKitchenFromReadingOrActing() throws Exception {
        String bearer = login("demo.cocina");
        mvc.perform(get("/orders/201").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk());
        mvc.perform(get("/orders/201").header(HttpHeaders.AUTHORIZATION, login("demo.cocina.cadiz")))
                .andExpect(status().isNotFound());

        access.revokeMembership(PLATFORM, FIRST_KITCHEN, FIRST_SITE, KITCHEN);
        try {
            mvc.perform(get(ME).header(HttpHeaders.AUTHORIZATION, bearer))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.memberships").isEmpty());
            mvc.perform(get("/orders").header(HttpHeaders.AUTHORIZATION, bearer))
                    .andExpect(status().isForbidden());
            mvc.perform(post("/orders/201/actions").header(HttpHeaders.AUTHORIZATION, bearer)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"requestId":"cc55ee45-0683-4f4d-8bc0-94c9c41e6870","expectedVersion":0,"action":"ACCEPT"}
                                    """))
                    .andExpect(status().isForbidden());
        } finally {
            access.grantMembership(PLATFORM, FIRST_KITCHEN, FIRST_SITE, KITCHEN);
        }
    }

    @Test
    void managementIsScopedAndMembershipMovesAreAuditedAndIdempotent() {
        access.grantMembership(PLATFORM, SECOND_KITCHEN, SECOND_SITE, RESTAURANT_ADMIN);
        access.grantMembership(SECOND_KITCHEN, CUSTOMER, SECOND_SITE, SUPPORT);
        assertThat(access.resolve(CUSTOMER).permitsAt(SECOND_SITE, AccessPermission.REFUNDS_REQUEST)).isTrue();
        assertThat(access.resolve(CUSTOMER).permitsAt(FIRST_SITE, AccessPermission.REFUNDS_REQUEST)).isFalse();
        assertThatThrownBy(() -> access.grantMembership(SECOND_KITCHEN, CUSTOMER, FIRST_SITE, SUPPORT))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> access.grantMembership(SECOND_KITCHEN, CUSTOMER, SECOND_SITE, RESTAURANT_ADMIN))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> access.grantMembership(SECOND_KITCHEN, SECOND_KITCHEN, SECOND_SITE, SUPPORT))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> access.issueInvitation(SECOND_KITCHEN, CUSTOMER, null, PLATFORM_ADMIN))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> access.issueInvitation(SECOND_KITCHEN, CUSTOMER, null, RIDER))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> access.moveMembership(SECOND_KITCHEN, CUSTOMER, SECOND_SITE, FIRST_SITE, SUPPORT))
                .isInstanceOf(AccessDeniedException.class);

        access.moveMembership(PLATFORM, CUSTOMER, SECOND_SITE, FIRST_SITE, SUPPORT);
        access.moveMembership(PLATFORM, CUSTOMER, SECOND_SITE, FIRST_SITE, SUPPORT);
        assertThat(access.resolve(CUSTOMER).permitsAt(FIRST_SITE, AccessPermission.REFUNDS_REQUEST)).isTrue();
        assertThat(access.resolve(CUSTOMER).permitsAt(SECOND_SITE, AccessPermission.REFUNDS_REQUEST)).isFalse();
        entityManager.flush();
        assertThat(jdbc.queryForList("""
                select actor_id, from_restaurant_id, to_restaurant_id from access_audit
                where action = 'MOVED' and user_id = ?
                """, CUSTOMER)).singleElement().satisfies(row -> {
            assertThat(row.get("actor_id")).isEqualTo(PLATFORM);
            assertThat(row.get("from_restaurant_id")).isEqualTo(SECOND_SITE);
            assertThat(row.get("to_restaurant_id")).isEqualTo(FIRST_SITE);
        });
    }

    @Test
    void invitationRequiresTheAssignedUserAndTokenAndCannotRestoreARevokedGrant() {
        var invite = access.issueInvitation(PLATFORM, CUSTOMER, FIRST_SITE, DISPATCHER);
        assertThat(invite.toString()).doesNotContain(invite.token());
        assertThat(invite.expiresAt()).isAfter(Instant.now());
        entityManager.flush();
        assertThat(jdbc.queryForObject("select token_digest from access_invitation where id = ?",
                String.class, invite.id())).matches("[0-9a-f]{64}").doesNotContain(invite.token());
        assertThatThrownBy(() -> access.acceptInvitation(SECOND_KITCHEN, invite.id(), invite.token()))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> access.acceptInvitation(CUSTOMER, invite.id(), "X".repeat(43)))
                .isInstanceOf(AccessDeniedException.class);

        access.acceptInvitation(CUSTOMER, invite.id(), invite.token());
        assertThat(access.resolve(CUSTOMER).permitsAt(FIRST_SITE, AccessPermission.DISPATCH_WRITE)).isTrue();
        access.revokeMembership(PLATFORM, CUSTOMER, FIRST_SITE, DISPATCHER);
        assertThatThrownBy(() -> access.acceptInvitation(CUSTOMER, invite.id(), invite.token()))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(access.resolve(CUSTOMER).memberships()).isEmpty();
        entityManager.flush();
        assertThat(jdbc.queryForList("select action from access_audit where invitation_id = ?", String.class, invite.id()))
                .containsExactlyInAnyOrder("INVITED", "GRANTED", "INVITATION_ACCEPTED");
    }

    @Test
    void pendingInvitationsCannotBeRedeemedAfterExpiryOrRevocation() {
        var cancelled = access.issueInvitation(PLATFORM, CUSTOMER, FIRST_SITE, SUPPORT);
        access.revokeInvitation(PLATFORM, cancelled.id());
        var expired = access.issueInvitation(PLATFORM, CUSTOMER, FIRST_SITE, SUPPORT);
        entityManager.flush();
        jdbc.update("update access_invitation set expires_at = ? where id = ?",
                OffsetDateTime.now(ZoneOffset.UTC).minusHours(1), expired.id());
        entityManager.clear();

        access.grantMembership(PLATFORM, FIRST_KITCHEN, FIRST_SITE, RESTAURANT_ADMIN);
        var issuerLostAccess = access.issueInvitation(FIRST_KITCHEN, CUSTOMER, FIRST_SITE, SUPPORT);
        access.revokeMembership(PLATFORM, FIRST_KITCHEN, FIRST_SITE, RESTAURANT_ADMIN);

        for (var invite : new AccessScopeService.IssuedInvitation[]{cancelled, expired, issuerLostAccess}) {
            assertThatThrownBy(() -> access.acceptInvitation(CUSTOMER, invite.id(), invite.token()))
                    .isInstanceOf(AccessDeniedException.class);
        }
        assertThat(access.resolve(CUSTOMER).memberships()).isEmpty();
    }

    @Test
    void riderInvitationsAndRevocationDoNotRewriteLegacyRoles() throws Exception {
        var invite = access.issueInvitation(PLATFORM, CUSTOMER, null, RIDER);
        access.acceptInvitation(CUSTOMER, invite.id(), invite.token());
        mvc.perform(get(ME).header(HttpHeaders.AUTHORIZATION, login("demo.catalogo")))
                .andExpect(jsonPath("$.globalRoles", containsInAnyOrder("CLIENT", "RIDER")))
                .andExpect(jsonPath("$.permissions", containsInAnyOrder(
                        "checkout:write", "orders:read", "orders:cancel", "delivery-pin:read", "rider:operate")));
        assertThat(users.findById(CUSTOMER).orElseThrow().getRoles()).extracting(Enum::name)
                .containsExactly("CLIENT");

        String rider = login("demo.reparto");
        mvc.perform(get("/orders/204").header(HttpHeaders.AUTHORIZATION, rider)).andExpect(status().isOk());
        access.revokeRider(PLATFORM, RIDER_ID);
        mvc.perform(get(ME).header(HttpHeaders.AUTHORIZATION, rider)).andExpect(jsonPath("$.globalRoles").isEmpty());
        mvc.perform(get("/orders/204").header(HttpHeaders.AUTHORIZATION, rider)).andExpect(status().isForbidden());
    }

    @Test
    void legacyEmployeeCreationAndEditEncodePasswordsAndKeepBossOutOfTheRoleMatrix() throws Exception {
        String admin = login("demo.admin");
        String email = "alta-cocina@example.test";
        var data = json.createObjectNode().put("name", "Ana").put("surname", "Prueba").put("email", email)
                .put("password", "AltaSegura24!").put("confirmPassword", "AltaSegura24!")
                .put("avatar", "avatar.png").put("idRestaurant", FIRST_SITE).put("isBoss", true);
        var created = mvc.perform(post("/employee").header(HttpHeaders.AUTHORIZATION, admin)
                        .contentType(MediaType.APPLICATION_JSON).content(data.toString()))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.password").doesNotExist())
                .andReturn().getResponse();
        long id = json.readTree(created.getContentAsString()).get("id").asLong();
        assertThat(passwords.matches("AltaSegura24!", users.findById(id).orElseThrow().getPassword())).isTrue();
        mvc.perform(get(ME).header(HttpHeaders.AUTHORIZATION, login(email, "AltaSegura24!")))
                .andExpect(jsonPath("$.memberships[0].roles[0]").value("KITCHEN"))
                .andExpect(jsonPath("$.globalRoles").isEmpty());

        data.put("password", "NuevaSegura24!").put("confirmPassword", "NuevaSegura24!").put("idRestaurant", SECOND_SITE);
        mvc.perform(put("/employee/{id}", id).header(HttpHeaders.AUTHORIZATION, admin)
                        .contentType(MediaType.APPLICATION_JSON).content(data.toString()))
                .andExpect(status().isOk());
        assertThat(passwords.matches("NuevaSegura24!", users.findById(id).orElseThrow().getPassword())).isTrue();
        mvc.perform(get(ME).header(HttpHeaders.AUTHORIZATION, login(email, "NuevaSegura24!")))
                .andExpect(jsonPath("$.memberships[0].restaurantId").value("102"))
                .andExpect(jsonPath("$.memberships[0].roles[0]").value("KITCHEN"));
    }

    @Test
    void publicRegistrationCreatesOnlyAClientWithAnEncodedPassword() throws Exception {
        String username = "alta-cliente@example.test";
        var response = mvc.perform(post("/auth/client-registration").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name":"Ana","surname":"Prueba","email":"alta-cliente@example.test",
                                  "password":"AltaSegura24!","confirmPassword":"AltaSegura24!",
                                  "avatar":"avatar.png","address":"Dirección de prueba","roles":["ADMIN","RIDER"]
                                }
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.roles", containsInAnyOrder("CLIENT")))
                .andReturn().getResponse();
        assertThat(passwords.matches("AltaSegura24!", users.findByUsername(username).orElseThrow().getPassword()))
                .isTrue();
        String bearer = "Bearer " + json.readTree(response.getContentAsString()).get("token").asText();
        mvc.perform(get(ME).header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.globalRoles", containsInAnyOrder("CLIENT")))
                .andExpect(jsonPath("$.memberships").isEmpty());
    }

    private String login(String username) throws Exception {
        return login(username, "SoloDemo24!");
    }

    private String login(String username, String password) throws Exception {
        var response = mvc.perform(post("/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(json.createObjectNode().put("username", username).put("password", password).toString()))
                .andExpect(status().isCreated()).andReturn().getResponse();
        return "Bearer " + json.readTree(response.getContentAsString()).get("token").asText();
    }
}
