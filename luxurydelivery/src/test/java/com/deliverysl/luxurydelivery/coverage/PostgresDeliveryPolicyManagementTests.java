package com.deliverysl.luxurydelivery.coverage;

import com.deliverysl.luxurydelivery.coverage.service.DeliveryEligibility;
import com.deliverysl.luxurydelivery.coverage.service.DeliveryEligibility.Eligible;
import com.deliverysl.luxurydelivery.coverage.service.DeliveryEligibility.Ineligible;
import com.deliverysl.luxurydelivery.coverage.service.VerifiedDeliveryCoverage;
import com.deliverysl.luxurydelivery.coverage.service.VerifiedDeliveryCoverage.VerifiedPoint;
import com.deliverysl.luxurydelivery.restaurant.repository.RestaurantRepository;
import com.deliverysl.luxurydelivery.security.jwt.access.JwtProvider;
import com.deliverysl.luxurydelivery.user.repository.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static com.deliverysl.luxurydelivery.coverage.service.DeliveryEligibility.Reason.*;
import static com.deliverysl.luxurydelivery.utils.DefaultsIds.DEFAULT_RESTAURANT_ID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@EnabledIfSystemProperty(named = "cat02.postgres.tests", matches = "true")
@SpringBootTest(properties = {"jwt.secret=local-test-signing-key-not-for-runtime", "spring.jpa.show-sql=false"})
@ActiveProfiles("postgres")
@AutoConfigureMockMvc
class PostgresDeliveryPolicyManagementTests {
    private static final String PATH = "/api/v1/coverage/restaurants/{restaurantId}/policy";
    private static final String OVERNIGHT = """
            {"timeZone":"Europe/Madrid","paused":false,
             "openings":[{"day":"SUNDAY","opensAt":"22:00","closesAt":"03:00"}],
             "closures":[{"startsAt":"2030-01-21T00:00:00+01:00","endsAt":"2030-01-21T01:00:00+01:00"}]}
            """;
    private static final String EMPTY = """
            {"timeZone":"UTC","paused":false,"openings":[],"closures":[]}
            """;
    private static final VerifiedPoint INSIDE = new VerifiedPoint(2, 1);

    @Autowired private JdbcClient jdbc;
    @Autowired private MockMvc mvc;
    @Autowired private JsonMapper json;
    @Autowired private JwtProvider tokens;
    @Autowired private UserRepository users;
    @Autowired private RestaurantRepository restaurants;
    @Autowired private VerifiedDeliveryCoverage precise;
    @Autowired private DeliveryEligibility postal;

    private final List<Long> restaurantIds = new ArrayList<>();
    private final List<Long> userIds = new ArrayList<>();
    private long site;
    private long actor;
    private String admin;

    @BeforeEach
    void setUp() {
        site = restaurant(true);
        actor = employee(site, "RESTAURANT_ADMIN");
        admin = bearer(actor);
    }

    @AfterEach
    void cleanUp() {
        // Use committed fixtures so different MockMvc threads exercise actual PostgreSQL locks.
        for (Long user : userIds) {
            jdbc.sql("DELETE FROM delivery.restaurant_membership WHERE user_id = :id").param("id", user).update();
            jdbc.sql("DELETE FROM delivery.global_role_grant WHERE user_id = :id").param("id", user).update();
            jdbc.sql("DELETE FROM delivery.employee WHERE id = :id").param("id", user).update();
            jdbc.sql("DELETE FROM delivery.admin WHERE id = :id").param("id", user).update();
            jdbc.sql("DELETE FROM delivery.user_roles WHERE user_id = :id").param("id", user).update();
            jdbc.sql("DELETE FROM delivery.usuario WHERE id = :id").param("id", user).update();
        }
        for (Long id : restaurantIds) {
            jdbc.sql("DELETE FROM delivery.restaurant WHERE id = :id").param("id", id).update();
        }
    }

    @Test
    void createsAndReplacesOnlyThePrecisePolicyUsingTheExistingEligibilityEngine() throws Exception {
        long otherSite = restaurant(true);
        membership(actor, otherSite, "RESTAURANT_ADMIN");
        String otherBefore = read(admin, otherSite).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String initial = revision(read(admin, site).andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.restaurantId").value(Long.toString(site)))
                .andExpect(jsonPath("$.policy").value(nullValue())));
        String open = revision(write(admin, site, initial, OVERNIGHT).andExpect(status().isOk())
                .andExpect(jsonPath("$.policy.timeZone").value("Europe/Madrid"))
                .andExpect(jsonPath("$.policy.openings[0].day").value("SUNDAY"))
                .andExpect(jsonPath("$.policy.closures[0].startsAt").value("2030-01-20T23:00:00Z")));
        assertThat(open).isNotEqualTo(initial);
        zone();

        assertOpen("2030-01-20T22:59:59Z");
        assertClosed("2030-01-20T23:00:00Z");
        assertOpen("2030-01-21T00:00:00Z");
        assertOpen("2030-01-21T01:59:59Z");
        assertClosed("2030-01-21T02:00:00Z");
        assertThat(precise.checkForQuote(site, INSIDE, Instant.parse("2030-01-21T00:00:00Z"), BigDecimal.ONE))
                .isEqualTo(new Ineligible(BELOW_MINIMUM));

        String paused = revision(write(admin, site, open, OVERNIGHT.replace("false", "true")).andExpect(status().isOk()));
        assertThat(precise.check(site, INSIDE, Instant.parse("2030-01-20T23:00:00Z"))).isEqualTo(new Ineligible(PAUSED));
        assertThat(postal.checkPostalCode(restaurants.findById(site).orElseThrow(), "41001", Instant.now()))
                .isInstanceOf(Eligible.class);
        write(admin, site, paused, EMPTY).andExpect(status().isOk())
                .andExpect(jsonPath("$.policy.openings").isEmpty()).andExpect(jsonPath("$.policy.closures").isEmpty());
        assertClosed("2030-01-21T00:00:00Z");
        assertThat(jdbc.sql("SELECT count(*) FROM delivery.delivery_zone WHERE restaurant_id = :id")
                .param("id", site).query(Long.class).single()).isEqualTo(1);
        read(admin, otherSite).andExpect(content().json(otherBefore, JsonCompareMode.STRICT));
    }

    @Test
    void appliesEditedLocalHoursAcrossTheClockChange() throws Exception {
        write(admin, site, revision(read(admin, site)), """
                {"timeZone":"Europe/Madrid","paused":false,"closures":[],
                 "openings":[{"day":"SUNDAY","opensAt":"02:15","closesAt":"03:15"}]}
                """).andExpect(status().isOk());
        zone();
        assertClosed("2030-03-31T00:59:59Z");
        assertOpen("2030-03-31T01:00:00Z");
        assertOpen("2030-10-27T00:15:00Z");
        assertOpen("2030-10-27T01:15:00Z");
        assertClosed("2030-10-27T02:15:00Z");
    }

    @Test
    void requiresEffectiveCatalogAdministrationAndHidesSitesOutsideTheScope() throws Exception {
        long other = restaurant(true);
        long inactive = restaurant(false);
        membership(actor, inactive, "RESTAURANT_ADMIN");
        String initial = revision(read(admin, site));
        read("", site).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("auth.session-required"));
        write("Bearer invalid", site, initial, EMPTY).andExpect(status().isUnauthorized());
        for (String token : List.of(bearer(employee(site, "KITCHEN")), platformBearer())) {
            read(token, site).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("access.forbidden"));
            write(token, site, initial, EMPTY).andExpect(status().isForbidden());
        }
        for (long unavailable : new long[]{other, inactive, Long.MAX_VALUE, DEFAULT_RESTAURANT_ID}) {
            read(admin, unavailable).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("restaurant.not-found"));
            write(admin, unavailable, initial, EMPTY).andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("restaurant.not-found"));
        }
        jdbc.sql("DELETE FROM delivery.restaurant_membership WHERE user_id = :id").param("id", actor).update();
        write(admin, site, initial, EMPTY).andExpect(status().isForbidden());
        assertThat(jdbc.sql("SELECT count(*) FROM delivery.delivery_policy WHERE restaurant_id = :id")
                .param("id", site).query(Long.class).single()).isZero();
    }

    @Test
    void rejectsMalformedOrUnusableDataWithoutChangingTheStoredPolicy() throws Exception {
        String initial = revision(read(admin, site));
        String revision = revision(write(admin, site, initial, OVERNIGHT));
        write(admin, site, revision, OVERNIGHT.replace("22:00", "24:00")).andExpect(status().isBadRequest());
        write(admin, site, revision, OVERNIGHT.replace("SUNDAY", "UNDAY")).andExpect(status().isBadRequest());
        write(admin, site, revision, OVERNIGHT.replace("false", "null")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fields['policy.paused'][0]").isNotEmpty());
        for (String invalidBoolean : List.of("2", "\"false\"")) {
            write(admin, site, revision, OVERNIGHT.replace("false", invalidBoolean)).andExpect(status().isBadRequest());
        }
        write(admin, site, "bad-revision", OVERNIGHT).andExpect(status().isBadRequest());
        for (String invalidId : List.of("0", "0" + site, "9999999999999999999")) {
            mvc.perform(get(PATH, invalidId).header(HttpHeaders.AUTHORIZATION, admin)).andExpect(status().isBadRequest());
        }
        invalid(revision, OVERNIGHT.replace("Europe/Madrid", "+01:00"), "policy.timeZone");
        invalid(revision, OVERNIGHT.replace("03:00", "22:00"), "policy.openings[0].closesAt");
        invalid(revision, OVERNIGHT.replace("01:00:00+01:00", "00:00:00+01:00"), "policy.closures[0].endsAt");
        invalid(revision, OVERNIGHT.replace("21T00:00:00", "32T00:00:00"), "policy.closures[0].startsAt");
        invalid(revision, OVERNIGHT.replace("03:00\"}]", """
                03:00"},{"day":"SUNDAY","opensAt":"22:00:00","closesAt":"03:00:00"}]"""),
                "policy.openings[1].closesAt");
        read(admin, site).andExpect(status().isOk()).andExpect(jsonPath("$.revision").value(revision));
    }

    @Test
    void concurrentFirstWritesFromDifferentAdminsAllowOnlyOnePolicyForTheSameRevision() throws Exception {
        String otherAdmin = bearer(employee(site, "RESTAURANT_ADMIN"));
        String initial = revision(read(admin, site));
        var barrier = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                return write(admin, site, initial, OVERNIGHT).andReturn().getResponse();
            });
            var second = pool.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                return write(otherAdmin, site, initial, EMPTY).andReturn().getResponse();
            });
            var firstResult = first.get(20, TimeUnit.SECONDS);
            var secondResult = second.get(20, TimeUnit.SECONDS);
            assertThat(List.of(firstResult.getStatus(), secondResult.getStatus())).containsExactlyInAnyOrder(200, 409);
            var winner = firstResult.getStatus() == 200 ? firstResult : secondResult;
            read(admin, site).andExpect(status().isOk())
                    .andExpect(content().json(winner.getContentAsString(), JsonCompareMode.STRICT));
        }
        write(admin, site, initial, EMPTY).andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("coverage.policy-conflict"))
                .andExpect(jsonPath("$.traceId", matchesPattern("[0-9a-f]{32}")));
    }

    private ResultActions read(String token, long id) throws Exception {
        return mvc.perform(get(PATH, id).header(HttpHeaders.AUTHORIZATION, token));
    }

    private ResultActions write(String token, long id, String expectedRevision, String policy) throws Exception {
        return mvc.perform(put(PATH, id).header(HttpHeaders.AUTHORIZATION, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"expectedRevision\":\"%s\",\"policy\":%s}".formatted(expectedRevision, policy)));
    }

    private String revision(ResultActions response) throws Exception {
        return json.readTree(response.andExpect(status().isOk()).andReturn().getResponse().getContentAsString())
                .path("revision").asString();
    }

    private void invalid(String revision, String policy, String field) throws Exception {
        write(admin, site, revision, policy).andExpect(status().isUnprocessableContent())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("coverage.invalid-policy"))
                .andExpect(jsonPath("$.fields['" + field + "'][0]").isNotEmpty());
    }

    private void assertOpen(String when) {
        assertThat(precise.check(site, INSIDE, Instant.parse(when))).isInstanceOfSatisfying(Eligible.class,
                result -> assertThat(result.tariff().fee()).isEqualByComparingTo("2.50"));
    }

    private void assertClosed(String when) {
        assertThat(precise.check(site, INSIDE, Instant.parse(when))).isEqualTo(new Ineligible(CLOSED));
    }

    private void zone() {
        jdbc.sql("""
                INSERT INTO delivery.delivery_zone(restaurant_id, area, priority, fee, minimum_subtotal, lead_minutes)
                VALUES (:id, public.ST_Multi(public.ST_GeomFromText('POLYGON((0 0,4 0,4 4,0 4,0 0))', 4326)),
                        1, 2.50, 10.00, 40)
                """).param("id", site).update();
    }

    private long restaurant(boolean active) {
        long id = jdbc.sql("""
                INSERT INTO delivery.restaurant(name, active, rating, delivery_accepting_orders, delivery_postal_code,
                    delivery_opens_at, delivery_closes_at, delivery_fee, delivery_lead_minutes)
                VALUES ('Fixture CAT-02 admin', :active, 0, true, '41001', TIME '00:00', TIME '00:00', 4.50, 40)
                RETURNING id
                """).param("active", active).query(Long.class).single();
        restaurantIds.add(id);
        return id;
    }

    private long user() {
        long id = jdbc.sql("INSERT INTO delivery.usuario(username, active) VALUES (:name, true) RETURNING id")
                .param("name", "fixture-cat02-" + UUID.randomUUID()).query(Long.class).single();
        userIds.add(id);
        return id;
    }

    private long employee(long restaurantId, String role) {
        long id = user();
        jdbc.sql("INSERT INTO delivery.employee(id, is_boss, restaurant_id) VALUES (:id, false, :site)")
                .param("id", id).param("site", restaurantId).update();
        jdbc.sql("INSERT INTO delivery.user_roles(user_id, roles) VALUES (:id, 2)").param("id", id).update();
        membership(id, restaurantId, role);
        return id;
    }

    private void membership(long user, long restaurantId, String role) {
        jdbc.sql("INSERT INTO delivery.restaurant_membership VALUES (gen_random_uuid(), :user, :site, :role)")
                .param("user", user).param("site", restaurantId).param("role", role).update();
    }

    private String platformBearer() {
        long id = user();
        jdbc.sql("INSERT INTO delivery.admin(id) VALUES (:id)").param("id", id).update();
        jdbc.sql("INSERT INTO delivery.user_roles(user_id, roles) VALUES (:id, 0)").param("id", id).update();
        jdbc.sql("INSERT INTO delivery.global_role_grant VALUES (gen_random_uuid(), :id, 'PLATFORM_ADMIN')")
                .param("id", id).update();
        return bearer(id);
    }

    private String bearer(long id) {
        return "Bearer " + tokens.generateToken(users.findById(id).orElseThrow());
    }
}
