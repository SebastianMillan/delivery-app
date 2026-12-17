package com.deliverysl.luxurydelivery.dispatch;

import com.deliverysl.luxurydelivery.LuxurydeliveryApplication;
import com.deliverysl.luxurydelivery.dispatch.service.DispatchException;
import com.deliverysl.luxurydelivery.dispatch.service.OrderAssignmentPort;
import com.deliverysl.luxurydelivery.security.jwt.access.JwtProvider;
import com.deliverysl.luxurydelivery.user.model.UserRole;
import com.deliverysl.luxurydelivery.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.http.HttpHeaders.CACHE_CONTROL;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@EnabledIfSystemProperty(named = "dsp01.postgres.tests", matches = "true")
@ActiveProfiles({"postgres", "dispatch"})
@SpringBootTest(properties = {
        "jwt.secret=local-test-signing-key-not-for-runtime",
        "app.dispatch.expiry-delay-ms=3600000"
})
@AutoConfigureMockMvc
class PostgresDispatchTests {
    private static final String AVAILABILITY = "/api/v1/rider/availability";
    private static final String MINE = "/api/v1/rider/offers";
    private static final String ORDERS = "/api/v1/orders/{orderId}/offers";
    private static final String ACTION = MINE + "/{offerId}/actions";

    @Autowired private JdbcClient jdbc;
    @Autowired private Environment env;
    @Autowired private MockMvc mvc;
    @Autowired private JwtProvider jwt;
    @Autowired private UserRepository users;
    @Autowired private JsonMapper json;
    @Autowired private AssignmentDouble port;

    private long site;
    private long otherSite;
    private long firstRider;
    private long secondRider;
    private long order;
    private String dispatcher;
    private String otherDispatcher;

    @BeforeEach
    void fixture() {
        port.calls.clear();
        port.reject = false;
        port.hold = null;
        site = site();
        otherSite = site();
        dispatcher = token(dispatcher(site));
        otherDispatcher = token(dispatcher(otherSite));
        firstRider = rider(true);
        secondRider = rider(true);
        order = order();
    }

    @Test
    void usesEffectivePermissionsAndReturnsOnlyOwnOffersWithoutDestination() throws Exception {
        mvc.perform(get(MINE)).andExpect(status().isUnauthorized());
        mvc.perform(get(MINE).header(AUTHORIZATION, token(rider(false)))).andExpect(status().isForbidden());
        mvc.perform(get(ORDERS, order).header(AUTHORIZATION, otherDispatcher)).andExpect(status().isNotFound());
        issue(otherDispatcher, order, issueBody(firstRider, 1, UUID.randomUUID())).andExpect(status().isNotFound());
        setAvailability(firstRider, null, true).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("dispatch.site-required"));
        setAvailability(firstRider, otherSite, true).andExpect(status().isOk());
        issue(dispatcher, order, issueBody(firstRider, 1, UUID.randomUUID())).andExpect(status().isUnprocessableContent());
        mvc.perform(put(AVAILABILITY).param("restaurantId", String.valueOf(site)).header(AUTHORIZATION, token(firstRider))
                        .contentType(APPLICATION_JSON).content("{\"available\":true,\"latitude\":1}"))
                .andExpect(status().isBadRequest());
        setAvailability(firstRider, site, true).andExpect(status().isOk());
        setAvailability(firstRider, null, true).andExpect(status().isOk());
        setAvailability(secondRider, site, true).andExpect(status().isOk());

        UUID requestId = UUID.randomUUID();
        issue(dispatcher, order, issueBody(firstRider, 0, UUID.randomUUID())).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("dispatch.stale-version"));
        UUID firstOffer = offerId(issue(dispatcher, order, issueBody(firstRider, 1, requestId)).andExpect(status().isCreated()));
        assertThat(jdbc.sql("""
                SELECT expires_at - statement_timestamp() BETWEEN interval '110 seconds' AND interval '120 seconds'
                FROM dispatch_offer WHERE id = :id
                """).param("id", firstOffer).query(Boolean.class).single()).isTrue();
        assertThat(offerId(issue(dispatcher, order, issueBody(firstRider, 1, requestId)).andExpect(status().isOk())))
                .isEqualTo(firstOffer);
        issue(dispatcher, order, issueBody(secondRider, 1, requestId)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("dispatch.request-id-reused"));
        issue(dispatcher, order, issueBody(firstRider, 1, UUID.randomUUID())).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("dispatch.offer-pending"));
        UUID secondOffer = issue(order, secondRider);

        var response = mvc.perform(get(MINE).header(AUTHORIZATION, token(firstRider)))
                .andExpect(status().isOk()).andExpect(header().string(CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].offerId").value(firstOffer.toString()))
                .andReturn().getResponse();
        assertThat(json.readTree(response.getContentAsByteArray()).get("items").get(0).propertyNames())
                .containsExactlyInAnyOrder("offerId", "orderId", "riderId", "restaurantId", "status", "expiresAt", "version");
        mvc.perform(get(ORDERS, order).param("size", "1").header(AUTHORIZATION, dispatcher))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.hasNext").value(true));

        var decline = action("DECLINE");
        respond(mvc, firstRider, secondOffer, decline).andExpect(status().isNotFound());
        respond(mvc, firstRider, firstOffer, decline).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DECLINED")).andExpect(jsonPath("$.version").value(1));
        respond(mvc, firstRider, firstOffer, decline).andExpect(status().isOk());
        assertThat(port.calls).isEmpty();
        jdbc.sql("DELETE FROM global_role_grant WHERE user_id = :rider").param("rider", secondRider).update();
        mvc.perform(get(MINE).header(AUTHORIZATION, token(secondRider))).andExpect(status().isForbidden());
        respond(mvc, secondRider, secondOffer, action("ACCEPT")).andExpect(status().isForbidden());
    }

    @Test
    void changingShiftInvalidatesOffersAndAnExistingLegacyAssignmentConsumesCapacity() throws Exception {
        setAvailability(firstRider, site, true).andExpect(status().isOk());
        UUID offer = issue(order, firstRider);
        setAvailability(firstRider, otherSite, true).andExpect(status().isOk());
        setAvailability(firstRider, site, true).andExpect(status().isOk());
        respond(mvc, firstRider, offer, action("ACCEPT")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("dispatch.offer-closed"));
        assertThat(storedStatus(offer)).isEqualTo("INVALIDATED");
        long assigned = order();
        jdbc.sql("UPDATE orders SET rider_id = :rider, state_order = 'ON_DELIVERY' WHERE id = :id")
                .param("id", assigned).param("rider", firstRider).update();
        issue(dispatcher, order, issueBody(firstRider, 1, UUID.randomUUID())).andExpect(status().isUnprocessableContent());
        assertThat(port.calls).isEmpty();
    }

    @Test
    void concurrentRidersProduceOneWinnerAndDoNotWriteOrders() throws Exception {
        setAvailability(firstRider, site, true).andExpect(status().isOk());
        setAvailability(secondRider, site, true).andExpect(status().isOk());
        UUID first = issue(order, firstRider);
        UUID second = issue(order, secondRider);
        jdbc.sql("UPDATE orders SET state_order = 'READY', version = 2 WHERE id = :id").param("id", order).update();
        var firstAction = action("ACCEPT");
        var secondAction = action("ACCEPT");

        assertThat(race("%FOR NO KEY UPDATE OF o FOR SHARE OF r%",
                () -> statusCode(firstRider, first, firstAction), () -> statusCode(secondRider, second, secondAction)))
                .containsExactlyInAnyOrder(200, 409);

        assertThat(port.calls).hasSize(1);
        var command = port.calls.getFirst();
        assertThat(command.expectedOrderVersion()).isEqualTo(2);
        assertThat(command.expectedOfferVersion()).isZero();
        assertThat(List.of(storedStatus(first), storedStatus(second))).containsExactlyInAnyOrder("ACCEPTED", "INVALIDATED");
        respond(mvc, command.riderId(), command.offerId(), command.riderId() == firstRider ? firstAction : secondAction)
                .andExpect(status().isOk()).andExpect(jsonPath("$.assignmentId").value(command.assignmentId().toString()));
        assertThat(port.calls).hasSize(1);
        assertThat(jdbc.sql("SELECT version, rider_id FROM orders WHERE id = :id").param("id", order).query().singleRow())
                .containsEntry("version", 2L).containsEntry("rider_id", null);
    }

    @Test
    void concurrentOrdersCannotReserveTheSameRiderTwice() throws Exception {
        setAvailability(firstRider, site, true).andExpect(status().isOk());
        UUID first = issue(order, firstRider);
        UUID second = issue(order(), firstRider);
        assertThat(race("%select id from usuario%for update%",
                () -> statusCode(firstRider, first, action("ACCEPT")), () -> statusCode(firstRider, second, action("ACCEPT"))))
                .containsExactlyInAnyOrder(200, 422);
        assertThat(port.calls).hasSize(1);
        assertThat(jdbc.sql("""
                SELECT count(*) FROM dispatch_offer WHERE rider_id = :rider AND assignment_id IS NOT NULL AND released_at IS NULL
                """).param("rider", firstRider).query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void rollsBackWhenPortRejectsAndCanRetryTheSameCommand() throws Exception {
        setAvailability(firstRider, site, true).andExpect(status().isOk());
        setAvailability(secondRider, site, true).andExpect(status().isOk());
        UUID offer = issue(order, firstRider);
        UUID competitor = issue(order, secondRider);
        var accept = action("ACCEPT");
        port.reject = true;
        respond(mvc, firstRider, offer, accept).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("dispatch.order-unavailable"));
        assertThat(storedStatus(offer)).isEqualTo("PENDING");
        assertThat(storedStatus(competitor)).isEqualTo("PENDING");
        port.reject = false;
        respond(mvc, firstRider, offer, accept).andExpect(status().isOk());
        assertThat(storedStatus(competitor)).isEqualTo("INVALIDATED");
    }

    @Test
    void expiryIsEnforcedBeforeTheWorkerAndRecoveredOnAnotherStartupWithoutThePort() throws Exception {
        setAvailability(firstRider, site, true).andExpect(status().isOk());
        UUID due = issue(order, firstRider);
        UUID fresh = issue(order(), firstRider);
        jdbc.sql("UPDATE dispatch_offer SET expires_at = statement_timestamp() - interval '1 second' WHERE id = :id")
                .param("id", due).update();
        respond(mvc, firstRider, due, action("ACCEPT")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("dispatch.offer-closed"));
        mvc.perform(get(ORDERS, order).header(AUTHORIZATION, dispatcher))
                .andExpect(jsonPath("$.items[0].status").value("EXPIRED")).andExpect(jsonPath("$.items[0].version").value(1));
        assertThat(storedStatus(due)).isEqualTo("PENDING");
        assertThat(port.calls).isEmpty();

        try (var restarted = new SpringApplicationBuilder(LuxurydeliveryApplication.class).profiles("postgres", "dispatch")
                .run("--server.address=127.0.0.1", "--server.port=0", "--spring.jpa.show-sql=false",
                        "--jwt.secret=" + env.getRequiredProperty("jwt.secret"),
                        "--app.dispatch.expiry-delay-ms=100")) {
            assertThat(restarted.getBeansOfType(OrderAssignmentPort.class)).isEmpty();
            await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(storedStatus(due)).isEqualTo("EXPIRED"));
            assertThat(jdbc.sql("SELECT version FROM dispatch_offer WHERE id = :id").param("id", due)
                    .query(Long.class).single()).isEqualTo(1);
            MockMvc restoredMvc = MockMvcBuilders.webAppContextSetup((WebApplicationContext) restarted)
                    .apply(springSecurity()).build();
            restoredMvc.perform(get(MINE).header(AUTHORIZATION, token(firstRider)))
                    .andExpect(jsonPath("$.items.length()").value(1))
                    .andExpect(jsonPath("$.items[0].offerId").value(fresh.toString()));
            respond(restoredMvc, firstRider, fresh, action("ACCEPT")).andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.code").value("dispatch.assignment-unavailable"));
            assertThat(storedStatus(fresh)).isEqualTo("PENDING");
            respond(restoredMvc, firstRider, fresh, action("DECLINE")).andExpect(status().isOk());
        }
    }

    private List<Integer> race(String lockQuery, Callable<Integer> one, Callable<Integer> two) throws Exception {
        var start = new CyclicBarrier(2);
        var hold = new Hold(new CountDownLatch(1), new CountDownLatch(1));
        port.hold = hold;
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return one.call();
            });
            var second = pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return two.call();
            });
            try {
                assertThat(hold.entered().await(5, TimeUnit.SECONDS)).isTrue();
                await().atMost(Duration.ofSeconds(5)).until(() -> jdbc.sql("""
                        SELECT EXISTS (SELECT 1 FROM pg_stat_activity WHERE datname = current_database()
                                       AND wait_event_type = 'Lock' AND query ILIKE :query)
                        """).param("query", lockQuery).query(Boolean.class).single());
            } finally {
                hold.release().countDown();
            }
            return List.of(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS));
        }
    }

    private long site() {
        return jdbc.sql("INSERT INTO restaurant (name, active, rating) VALUES ('Sede DSP sintética', true, 0) RETURNING id")
                .query(Long.class).single();
    }

    private long order() {
        return jdbc.sql("""
                INSERT INTO orders (restaurant_id, state_order, active, version, payment_status, delivery_street)
                VALUES (:site, 'IN_KITCHEN', true, 1, 'CAPTURED', 'Destino sintético privado') RETURNING id
                """).param("site", site).query(Long.class).single();
    }

    private long user(UserRole role) {
        long id = jdbc.sql("INSERT INTO usuario (username, active) VALUES (:name, true) RETURNING id")
                .param("name", UUID.randomUUID().toString()).query(Long.class).single();
        jdbc.sql("INSERT INTO user_roles VALUES (:id, :role)").param("id", id).param("role", role.ordinal()).update();
        return id;
    }

    private long dispatcher(long at) {
        long id = user(UserRole.EMPLOYEE);
        jdbc.sql("INSERT INTO employee (id, is_boss, restaurant_id) VALUES (:id, false, :site)")
                .param("id", id).param("site", at).update();
        jdbc.sql("""
                INSERT INTO restaurant_membership (id, user_id, restaurant_id, role)
                VALUES (gen_random_uuid(), :id, :site, 'DISPATCHER')
                """).param("id", id).param("site", at).update();
        return id;
    }

    private long rider(boolean grant) {
        long id = user(UserRole.RIDER);
        jdbc.sql("INSERT INTO rider (id, location) VALUES (:id, 'Ubicación sintética privada')").param("id", id).update();
        if (grant) {
            jdbc.sql("INSERT INTO global_role_grant (id, user_id, role) VALUES (gen_random_uuid(), :id, 'RIDER')")
                    .param("id", id).update();
        }
        return id;
    }

    private String token(long id) {
        return "Bearer " + jwt.generateToken(users.findById(id).orElseThrow());
    }

    private ResultActions setAvailability(long user, Long at, boolean available) throws Exception {
        var request = put(AVAILABILITY).header(AUTHORIZATION, token(user)).contentType(APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("available", available)));
        if (at != null) {
            request.param("restaurantId", at.toString());
        }
        return mvc.perform(request);
    }

    private ResultActions issue(String actor, long orderId, Map<String, ?> body) throws Exception {
        return mvc.perform(post(ORDERS, orderId).header(AUTHORIZATION, actor).contentType(APPLICATION_JSON)
                .content(json.writeValueAsBytes(body)));
    }

    private UUID issue(long orderId, long riderId) throws Exception {
        return offerId(issue(dispatcher, orderId, issueBody(riderId, 1, UUID.randomUUID())).andExpect(status().isCreated()));
    }

    private Map<String, ?> issueBody(long riderId, long version, UUID requestId) {
        return Map.of("riderId", String.valueOf(riderId), "requestId", requestId, "expectedVersion", version);
    }

    private Map<String, ?> action(String action) {
        return Map.of("action", action, "requestId", UUID.randomUUID(), "expectedVersion", 0);
    }

    private ResultActions respond(MockMvc backend, long riderId, UUID offer, Map<String, ?> body) throws Exception {
        return backend.perform(post(ACTION, offer).header(AUTHORIZATION, token(riderId)).contentType(APPLICATION_JSON)
                .content(json.writeValueAsBytes(body)));
    }

    private int statusCode(long riderId, UUID offer, Map<String, ?> action) throws Exception {
        return respond(mvc, riderId, offer, action).andReturn().getResponse().getStatus();
    }

    private UUID offerId(ResultActions result) throws Exception {
        return UUID.fromString(json.readTree(result.andReturn().getResponse().getContentAsByteArray()).get("offerId").asText());
    }

    private String storedStatus(UUID offer) {
        return jdbc.sql("SELECT status FROM dispatch_offer WHERE id = :id").param("id", offer).query(String.class).single();
    }

    @TestConfiguration
    static class TestPort {
        @Bean
        AssignmentDouble assignmentDouble(JdbcClient jdbc) {
            return new AssignmentDouble(jdbc);
        }
    }

    static class AssignmentDouble implements OrderAssignmentPort {
        final List<AcceptOffer> calls = new CopyOnWriteArrayList<>();
        final JdbcClient jdbc;
        volatile boolean reject;
        volatile Hold hold;

        AssignmentDouble(JdbcClient jdbc) {
            this.jdbc = jdbc;
        }

        @Override
        public void accept(AcceptOffer command) {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
            assertThat(jdbc.sql("SELECT assignment_id FROM dispatch_offer WHERE id = :id")
                    .param("id", command.offerId()).query(UUID.class).single()).isEqualTo(command.assignmentId());
            calls.add(command);
            if (reject) {
                throw new DispatchException(HttpStatus.CONFLICT, "dispatch.order-unavailable", "Pedido de prueba no asignable.");
            }
            if (hold != null) {
                hold.entered().countDown();
                try {
                    assertThat(hold.release().await(15, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(interrupted);
                }
            }
        }
    }

    record Hold(CountDownLatch entered, CountDownLatch release) {}
}
