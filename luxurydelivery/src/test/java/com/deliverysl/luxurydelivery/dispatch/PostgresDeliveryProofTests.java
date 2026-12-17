package com.deliverysl.luxurydelivery.dispatch;

import com.deliverysl.luxurydelivery.events.LocalKafka;
import com.deliverysl.luxurydelivery.events.OrderEvent;
import com.deliverysl.luxurydelivery.events.OrderEventJson;
import com.deliverysl.luxurydelivery.events.OrderEventOutbox;
import com.deliverysl.luxurydelivery.events.OrderEventRelay;
import com.deliverysl.luxurydelivery.security.jwt.access.JwtProvider;
import com.deliverysl.luxurydelivery.user.model.UserRole;
import com.deliverysl.luxurydelivery.user.repository.UserRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.http.HttpHeaders.CACHE_CONTROL;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@EnabledIfSystemProperty(named = "dsp01.postgres.tests", matches = "true")
@ActiveProfiles({"postgres", "dispatch", "delivery-proof"})
@SpringBootTest(properties = {
        "jwt.secret=local-test-signing-key-not-for-runtime",
        "spring.jpa.show-sql=false",
        "app.dispatch.expiry-delay-ms=3600000"
})
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
class PostgresDeliveryProofTests {
    private static final String ACTIVE_ASSIGNMENT = "/api/v1/rider/assignment";
    private static final String ASSIGNMENT = "/api/v1/assignments/";
    private static final String ORDERS = "/api/v1/orders/";

    @Autowired private JdbcClient jdbc;
    @Autowired private MockMvc mvc;
    @Autowired private JwtProvider jwt;
    @Autowired private UserRepository users;
    @Autowired private JsonMapper json;
    @Autowired private OrderEventJson eventJson;
    @Autowired private OrderEventOutbox outbox;
    @Autowired private PlatformTransactionManager transactions;

    private long site;
    private long owner;
    private long rider;
    private long dispatcher;

    @DynamicPropertySource
    static void secret(DynamicPropertyRegistry registry) {
        byte[] key = new byte[32];
        new SecureRandom().nextBytes(key);
        String encoded = Base64.getEncoder().encodeToString(key);
        registry.add("app.dispatch.pin-secret", () -> encoded);
    }

    @BeforeEach
    void fixture() throws Exception {
        site = jdbc.sql("""
                INSERT INTO restaurant (name, active, rating, location, delivery_postal_code, delivery_pickup_address)
                VALUES ('Sede de prueba', true, 0, 'Sevilla', '41001', 'Sede sintética') RETURNING id
                """).query(Long.class).single();
        owner = actor(UserRole.CLIENT);
        rider = actor(UserRole.RIDER);
        dispatcher = actor(UserRole.EMPLOYEE);
        mvc.perform(put("/api/v1/rider/availability").param("restaurantId", String.valueOf(site))
                        .header(AUTHORIZATION, token(rider)).contentType(APPLICATION_JSON).content("{\"available\":true}"))
                .andExpect(status().isOk());
    }

    @Test
    void picksUpOnlyReadyAndReturnsPinOnlyToOwnerUntilDelivery(CapturedOutput output) throws Exception {
        long otherRider = actor(UserRole.RIDER);
        long otherClient = actor(UserRole.CLIENT);
        mvc.perform(get(ACTIVE_ASSIGNMENT)).andExpect(status().isUnauthorized());
        read(ACTIVE_ASSIGNMENT, otherRider).andExpect(status().isNoContent());
        long order = order("IN_KITCHEN");
        UUID assignment = assign(order, rider, 1);
        read(ACTIVE_ASSIGNMENT, rider).andExpect(status().isOk()).andExpect(header().string(CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.assignmentId").value(assignment.toString()))
                .andExpect(jsonPath("$.availableActions").isEmpty())
                .andExpect(jsonPath("$.pickupAddress.line").value("Sede sintética"))
                .andExpect(jsonPath("$.deliveryAddress").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.pin").doesNotHaveJsonPath());
        read(ASSIGNMENT + assignment, otherRider).andExpect(status().isNotFound());
        read(pinPath(order), otherClient).andExpect(status().isNotFound());
        read(pinPath(order), rider).andExpect(status().isForbidden());
        read(pinPath(order), owner).andExpect(status().isConflict());
        var pickup = command("PICK_UP", 0);
        act(assignment, rider, pickup).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("dispatch.invalid-transition"));
        postAs(ORDERS + order + "/actions", dispatcher, command("MARK_READY", 2)).andExpect(status().isOk());
        postAs("/orders/" + order + "/actions", rider, command("PICK_UP", 3)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("order.delivery-via-assignment"));
        act(assignment, rider, pickup).andExpect(status().isOk()).andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.availableActions[0]").value("DELIVER"))
                .andExpect(jsonPath("$.deliveryAddress.line").value("Destino sintético"))
                .andExpect(jsonPath("$.pin").doesNotHaveJsonPath());
        act(assignment, rider, pickup).andExpect(status().isOk()).andExpect(jsonPath("$.version").value(1));
        String pin = readPin(order, owner);
        postAs("/orders/" + order + "/actions", rider, command("DELIVER", 4)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("order.delivery-via-assignment"));
        act(assignment, rider, delivery(0, pin)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("dispatch.stale-version"));
        act(assignment, rider, Map.of("action", "DELIVER", "expectedVersion", 1,
                "requestId", UUID.randomUUID(), "pin", 123456)).andExpect(status().isBadRequest());
        act(assignment, rider, Map.of("action", "DELIVER", "expectedVersion", 1.1,
                "requestId", UUID.randomUUID(), "pin", pin)).andExpect(status().isBadRequest());
        assertThat(attempts(assignment)).isZero();
        var deliver = delivery(1, pin);
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            assertThatCode(() -> act(assignment, rider, deliver).andExpect(status().isOk())).doesNotThrowAnyException();
            tx.setRollbackOnly();
        });
        read(ACTIVE_ASSIGNMENT, rider).andExpect(jsonPath("$.orderState").value("ON_DELIVERY"));
        JsonNode completed = body(act(assignment, rider, deliver).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED")).andExpect(jsonPath("$.version").value(2))
                .andExpect(jsonPath("$.orderState").value("DELIVERED"))
                .andExpect(jsonPath("$.deliveryAddress").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.pin").doesNotHaveJsonPath()));
        assertThat(body(act(assignment, rider, deliver).andExpect(status().isOk()))).isEqualTo(completed);
        assertThat(body(read(ASSIGNMENT + assignment, rider).andExpect(status().isOk()))).isEqualTo(completed);
        act(assignment, rider, Map.of("action", "DELIVER", "expectedVersion", 1,
                "requestId", deliver.get("requestId"), "pin", otherPin(pin))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("dispatch.request-id-reused"));
        act(assignment, rider, delivery(2, pin)).andExpect(status().isConflict());
        read(pinPath(order), owner).andExpect(status().isConflict());
        read(ACTIVE_ASSIGNMENT, rider).andExpect(status().isNoContent());
        assertThat(jdbc.sql("SELECT action FROM order_event WHERE order_id = :id ORDER BY id")
                .param("id", order).query(String.class).list()).containsExactly("ASSIGN", "MARK_READY", "PICK_UP", "DELIVER");
        assertThat(output.getAll()).doesNotContain("\"pin\":\"" + pin + "\"", "PIN " + pin);
    }

    @Test
    void knowingThePinDoesNotAuthorizeDeliveryOfAnotherRidersAssignment() throws Exception {
        long order = order("READY");
        UUID assignment = pickedUp(order, rider);
        String pin = readPin(order, owner);
        long otherRider = actor(UserRole.RIDER);
        act(assignment, otherRider, delivery(1, pin)).andExpect(status().isNotFound());
        jdbc.sql("DELETE FROM global_role_grant WHERE user_id = :rider").param("rider", rider).update();
        act(assignment, rider, delivery(1, pin)).andExpect(status().isForbidden());
        assertThat(attempts(assignment)).isZero();
        read(pinPath(order), owner).andExpect(status().isOk());
    }

    @Test
    void durableAttemptsCannotBeBypassedByRetriesOrBySubmittingTheRightPinAfterExhaustion() throws Exception {
        long order = order("READY");
        UUID assignment = pickedUp(order, rider);
        String pin = readPin(order, owner);
        var wrong = delivery(1, otherPin(pin));
        act(assignment, rider, wrong).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("delivery.pin-invalid"));
        act(assignment, rider, Map.of("action", "DELIVER", "expectedVersion", 1, "requestId", wrong.get("requestId"),
                "pin", pin)).andExpect(status().isUnprocessableContent());
        assertThat(attempts(assignment)).isEqualTo(1);
        for (int attempt = 2; attempt <= 3; attempt++) {
            act(assignment, rider, delivery(1, otherPin(pin))).andExpect(status().isUnprocessableContent());
        }
        act(assignment, rider, delivery(1, pin)).andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("delivery.pin-attempts-exhausted"));
        act(assignment, rider, wrong).andExpect(status().isUnprocessableContent());
        assertThat(attempts(assignment)).isEqualTo(3);
        read(pinPath(order), owner).andExpect(status().isConflict());
        read(ACTIVE_ASSIGNMENT, rider).andExpect(jsonPath("$.orderState").value("ON_DELIVERY"))
                .andExpect(jsonPath("$.availableActions").isEmpty()).andExpect(jsonPath("$.version").value(1));
    }

    @Test
    void expiresByPersistedDeadlineAndRejectsAnOldAssignmentEvenForTheSameRider() throws Exception {
        long order = order("READY");
        UUID revoked = assign(order, rider, 1);
        long admin = actor(UserRole.ADMIN);
        postAs("/orders/" + order + "/actions", admin, Map.of("action", "UNASSIGN", "requestId", UUID.randomUUID(),
                "expectedVersion", 2, "reason", "Reasignar")).andExpect(status().isOk());
        UUID active = assign(order, rider, 3);
        act(revoked, rider, command("PICK_UP", 0)).andExpect(status().isNotFound());
        read(ASSIGNMENT + revoked, rider).andExpect(status().isNotFound());
        act(active, rider, command("PICK_UP", 0)).andExpect(status().isOk());
        String pin = readPin(order, owner);
        jdbc.sql("""
                UPDATE dispatch_delivery_proof SET expires_at = statement_timestamp() - interval '1 second'
                WHERE assignment_id = :assignment
                """).param("assignment", active).update();
        act(revoked, rider, delivery(1, pin)).andExpect(status().isNotFound());
        act(active, rider, delivery(1, pin)).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("delivery.pin-expired"));
        assertThat(attempts(active)).isZero();
        read(pinPath(order), owner).andExpect(status().isConflict());
    }

    @Test
    void concurrentRequestsWithTheValidPinCanDeliverOnlyOnce() throws Exception {
        long order = order("READY");
        UUID assignment = pickedUp(order, rider);
        String pin = readPin(order, owner);
        var barrier = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var one = pool.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                return act(assignment, rider, delivery(1, pin)).andReturn().getResponse().getStatus();
            });
            var two = pool.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                return act(assignment, rider, delivery(1, pin)).andReturn().getResponse().getStatus();
            });
            assertThat(List.of(one.get(15, TimeUnit.SECONDS), two.get(15, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(200, 409);
        }
        assertThat(jdbc.sql("SELECT count(*) FROM order_event WHERE order_id = :id AND action = 'DELIVER'")
                .param("id", order).query(Long.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("""
                SELECT p.consumed_at IS NOT NULL AND f.released_at IS NOT NULL
                FROM dispatch_delivery_proof p JOIN dispatch_offer f USING (assignment_id)
                WHERE p.assignment_id = :assignment
                """).param("assignment", assignment).query(Boolean.class).single()).isTrue();
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "EVT01_KAFKA_HOME", matches = ".+")
    void publishesOnlyOrderStateAfterAssignmentWithoutPinOrAddress(@TempDir Path temp) throws Exception {
        long order = order("READY");
        UUID assignment = pickedUp(order, rider);
        String pin = readPin(order, owner);
        act(assignment, rider, delivery(1, pin)).andExpect(status().isOk());
        int pending = jdbc.sql("SELECT count(*) FROM order_event_outbox WHERE published_at IS NULL").query(Integer.class).single();
        try (var broker = new LocalKafka(temp)) {
            broker.start();
            broker.createTopic();
            var producer = broker.producerFactory();
            var metrics = new SimpleMeterRegistry();
            try {
                var relay = new OrderEventRelay(outbox, new KafkaTemplate<>(producer), transactions, metrics);
                for (int sent = 0; sent < pending; sent++) {
                    assertThat(relay.publishNext()).isTrue();
                }
                assertThat(relay.publishNext()).isFalse();
                var events = broker.readRecords(pending).stream()
                        .filter(record -> record.key().equals(Long.toString(order)))
                        .map(record -> eventJson.read(record.value())).toList();
                assertThat(events).extracting(OrderEvent::eventType)
                        .containsExactly("dispatch.assignment-accepted", "order.state-changed", "order.state-changed");
                assertThat(events).extracting(OrderEvent::eventSequence).containsExactly(1L, 2L, 3L);
                assertThat(events.get(1).payload()).isEqualTo(json.createObjectNode().put("state", "ON_DELIVERY"));
                assertThat(events.getLast().payload()).isEqualTo(json.createObjectNode().put("state", "DELIVERED"));
            } finally {
                producer.destroy();
                metrics.close();
            }
        }
    }

    private UUID pickedUp(long order, long by) throws Exception {
        UUID assignment = assign(order, by, 1);
        act(assignment, by, command("PICK_UP", 0)).andExpect(status().isOk());
        return assignment;
    }

    private UUID assign(long order, long by, long version) throws Exception {
        String offer = body(postAs(ORDERS + order + "/offers", dispatcher,
                Map.of("requestId", UUID.randomUUID(), "expectedVersion", version, "riderId", Long.toString(by)))
                .andExpect(status().isCreated())).path("offerId").stringValue();
        return UUID.fromString(body(postAs("/api/v1/rider/offers/" + offer + "/actions", by, command("ACCEPT", 0))
                .andExpect(status().isOk())).path("assignmentId").stringValue());
    }

    private long order(String state) {
        return jdbc.sql("""
                INSERT INTO orders (restaurant_id, client_id, state_order, active, version, payment_status,
                    create_date, pickup_address, delivery_street, delivery_city, delivery_postal_code, accept_by)
                VALUES (:site, :owner, :state, true, 1, 'CAPTURED', statement_timestamp(),
                    'Sede sintética', 'Destino sintético', 'Sevilla', '41001', statement_timestamp() + interval '10 minutes')
                RETURNING id
                """).param("site", site).param("owner", owner).param("state", state).query(Long.class).single();
    }

    private long actor(UserRole role) {
        long id = jdbc.sql("INSERT INTO usuario (username, active) VALUES (:name, true) RETURNING id")
                .param("name", UUID.randomUUID().toString()).query(Long.class).single();
        jdbc.sql("INSERT INTO user_roles VALUES (:id, :role)").param("id", id).param("role", role.ordinal()).update();
        switch (role) {
            case CLIENT -> jdbc.sql("INSERT INTO client (id) VALUES (:id)").param("id", id).update();
            case ADMIN -> jdbc.sql("INSERT INTO admin (id) VALUES (:id)").param("id", id).update();
            case RIDER -> {
                jdbc.sql("INSERT INTO rider (id) VALUES (:id)").param("id", id).update();
                jdbc.sql("INSERT INTO global_role_grant (id, user_id, role) VALUES (gen_random_uuid(), :id, 'RIDER')")
                        .param("id", id).update();
            }
            case EMPLOYEE -> {
                jdbc.sql("INSERT INTO employee (id, is_boss, restaurant_id) VALUES (:id, false, :site)")
                        .param("site", site).param("id", id).update();
                jdbc.sql("""
                        INSERT INTO restaurant_membership (id, user_id, restaurant_id, role) VALUES
                           (gen_random_uuid(), :id, :site, 'DISPATCHER'), (gen_random_uuid(), :id, :site, 'KITCHEN')
                        """).param("id", id).param("site", site).update();
            }
        }
        return id;
    }

    private String pinPath(long order) {
        return ORDERS + order + "/delivery-pin";
    }

    private String readPin(long order, long by) throws Exception {
        var body = body(read(pinPath(order), by).andExpect(status().isOk())
                .andExpect(header().string(CACHE_CONTROL, "no-store")));
        assertThat(body.propertyNames()).containsExactlyInAnyOrder("pin", "expiresAt");
        return body.path("pin").stringValue();
    }

    private String otherPin(String pin) {
        return pin.equals("000000") ? "000001" : "000000";
    }

    private int attempts(UUID id) {
        return jdbc.sql("SELECT cardinality(failed_request_ids) FROM dispatch_delivery_proof WHERE assignment_id = :id")
                .param("id", id).query(Integer.class).single();
    }

    private String token(long id) {
        return "Bearer " + jwt.generateToken(users.findById(id).orElseThrow());
    }

    private ResultActions read(String path, long by) throws Exception {
        return mvc.perform(get(path).header(AUTHORIZATION, token(by)));
    }

    private ResultActions act(UUID assignment, long by, Map<String, ?> request) throws Exception {
        return postAs(ASSIGNMENT + assignment + "/actions", by, request);
    }

    private ResultActions postAs(String path, long by, Map<String, ?> request) throws Exception {
        return mvc.perform(post(path).header(AUTHORIZATION, token(by)).contentType(APPLICATION_JSON)
                .content(json.writeValueAsBytes(request)));
    }

    private JsonNode body(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsByteArray());
    }

    private Map<String, ?> command(String action, long version) {
        return Map.of("action", action, "requestId", UUID.randomUUID(), "expectedVersion", version);
    }

    private Map<String, ?> delivery(long version, String pin) {
        return Map.of("action", "DELIVER", "requestId", UUID.randomUUID(), "expectedVersion", version, "pin", pin);
    }
}
