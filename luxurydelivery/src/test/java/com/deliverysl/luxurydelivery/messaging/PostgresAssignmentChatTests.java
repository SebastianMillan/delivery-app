package com.deliverysl.luxurydelivery.messaging;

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
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.http.HttpHeaders.CACHE_CONTROL;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@EnabledIfSystemProperty(named = "msg03.postgres.tests", matches = "true")
@ActiveProfiles({"postgres", "dispatch", "delivery-proof", "assignment-chat"})
@SpringBootTest(properties = {
        "jwt.secret=local-test-signing-key-not-for-runtime",
        "app.dispatch.pin-secret=cmFuZG9tLXRlc3Qta2V5LW5vdC1mb3ItcnVudGltZS0=",
        "spring.jpa.show-sql=false",
        "app.dispatch.expiry-delay-ms=3600000"
})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ExtendWith(OutputCaptureExtension.class)
class PostgresAssignmentChatTests {
    private static final String ASSIGNMENTS = "/api/v1/assignments/";
    private static final String ORDERS = "/api/v1/orders/";
    private static final String PRIVATE_TEXT = "Texto sintético que no debe salir del chat";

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
    private long order;
    private UUID assignment;

    @BeforeEach
    void fixture() throws Exception {
        site = jdbc.sql("""
                INSERT INTO restaurant (name, active, rating, location, delivery_postal_code, delivery_pickup_address)
                VALUES ('Sede chat', true, 0, 'Sevilla', '41001', 'Sede sintética') RETURNING id
                """).query(Long.class).single();
        owner = actor(UserRole.CLIENT);
        rider = actor(UserRole.RIDER);
        dispatcher = actor(UserRole.EMPLOYEE);
        order = jdbc.sql("""
                INSERT INTO orders (restaurant_id, client_id, state_order, active, version, payment_status,
                    create_date, pickup_address, delivery_street, delivery_city, delivery_postal_code, accept_by)
                VALUES (:site, :owner, 'READY', true, 1, 'CAPTURED', statement_timestamp(),
                    'Sede sintética', 'Destino sintético', 'Sevilla', '41001', statement_timestamp() + interval '10 minutes')
                RETURNING id
                """).param("site", site).param("owner", owner).query(Long.class).single();
        mvc.perform(put("/api/v1/rider/availability").param("restaurantId", String.valueOf(site))
                        .header(AUTHORIZATION, token(rider)).contentType(APPLICATION_JSON).content("{\"available\":true}"))
                .andExpect(status().isOk());
        assignment = assign(1);
    }

    @Test
    void concurrentRetriesAndDifferentActorsProduceOneMessagePerActorAndAnOrderedHistory() throws Exception {
        var clientMessageId = UUID.randomUUID();
        var barrier = new CyclicBarrier(3);
        try (var pool = Executors.newFixedThreadPool(3)) {
            var one = pool.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                return body(send(assignment, owner, clientMessageId, PRIVATE_TEXT).andExpect(status().isOk()));
            });
            var retry = pool.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                return body(send(assignment, owner, clientMessageId, PRIVATE_TEXT).andExpect(status().isOk()));
            });
            var reply = pool.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                return body(send(assignment, rider, clientMessageId, "Entendido").andExpect(status().isOk()));
            });
            JsonNode sent = one.get(15, TimeUnit.SECONDS);
            assertThat(retry.get(15, TimeUnit.SECONDS)).isEqualTo(sent);
            assertThat(reply.get(15, TimeUnit.SECONDS).path("messageId")).isNotEqualTo(sent.path("messageId"));
        }
        send(assignment, owner, clientMessageId, "Otro texto").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("messaging.client-message-id-reused"));
        JsonNode first = body(history(assignment, rider, 0, 1).andExpect(status().isOk())
                .andExpect(header().string(CACHE_CONTROL, "no-store")).andExpect(jsonPath("$.hasNext").value(true))
                .andExpect(jsonPath("$.items[0].sequence").value(1)).andExpect(jsonPath("$.nextAfter").value(1)));
        send(assignment, rider, UUID.randomUUID(), "Estoy llegando").andExpect(jsonPath("$.sequence").value(3));
        JsonNode later = body(history(assignment, owner, first.path("nextAfter").intValue(), 2)
                .andExpect(jsonPath("$.items[0].sequence").value(2)).andExpect(jsonPath("$.items[1].sequence").value(3))
                .andExpect(jsonPath("$.hasNext").value(false)).andExpect(jsonPath("$.nextAfter").value(3)));
        history(assignment, owner, later.path("nextAfter").intValue(), 20).andExpect(jsonPath("$.items").isEmpty())
                .andExpect(jsonPath("$.nextAfter").value(3));
        var events = events();
        assertThat(events).extracting(OrderEvent::eventType)
                .containsExactly("dispatch.assignment-accepted", "message.created", "message.created", "message.created");
        assertThat(events).extracting(OrderEvent::eventSequence).containsExactly(1L, 2L, 3L, 4L);
        assertThat(events).extracting(OrderEvent::aggregateVersion).containsOnly(2L);
        assertThat(events.subList(1, 4)).extracting(event -> event.payload().toString()).containsExactly(
                payloadFor(first.path("items").get(0)), payloadFor(later.path("items").get(0)),
                payloadFor(later.path("items").get(1)));
    }

    @Test
    void revalidatesRolesAndOwnershipAndDeniesAClosedOrder() throws Exception {
        long otherClient = actor(UserRole.CLIENT);
        long otherRider = actor(UserRole.RIDER);
        var key = UUID.randomUUID();
        mvc.perform(get(path(assignment))).andExpect(status().isUnauthorized());
        mvc.perform(post(path(assignment)).contentType(APPLICATION_JSON).content("{}")).andExpect(status().isUnauthorized());
        var lookup = ORDERS + order + "/chat-assignment";
        mvc.perform(get(lookup).header(AUTHORIZATION, token(owner))).andExpect(status().isOk())
                .andExpect(header().string(CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.assignmentId").value(assignment.toString()));
        mvc.perform(get(lookup).header(AUTHORIZATION, token(otherClient))).andExpect(status().isNotFound());
        mvc.perform(get(lookup).header(AUTHORIZATION, token(rider))).andExpect(status().isForbidden());
        for (long outsider : List.of(otherClient, otherRider)) {
            history(assignment, outsider, 0, 20).andExpect(status().isNotFound());
            send(assignment, outsider, key, PRIVATE_TEXT).andExpect(status().isNotFound());
        }
        history(assignment, dispatcher, 0, 20).andExpect(status().isForbidden());
        send(assignment, dispatcher, key, PRIVATE_TEXT).andExpect(status().isForbidden());
        send(assignment, owner, key, PRIVATE_TEXT).andExpect(status().isOk());

        String oldToken = token(rider);
        jdbc.sql("DELETE FROM global_role_grant WHERE user_id = :id AND role = 'RIDER'").param("id", rider).update();
        mvc.perform(get(path(assignment)).header(AUTHORIZATION, oldToken)).andExpect(status().isForbidden());
        postAs(path(assignment), oldToken, Map.of("clientMessageId", key, "text", PRIVATE_TEXT))
                .andExpect(status().isForbidden());
        grantRider(rider);

        postAs(ASSIGNMENTS + assignment + "/actions", token(rider), command("PICK_UP", 0)).andExpect(status().isOk());
        String pin = body(mvc.perform(get(ORDERS + order + "/delivery-pin").header(AUTHORIZATION, token(owner))))
                .path("pin").stringValue();
        postAs(ASSIGNMENTS + assignment + "/actions", token(rider),
                Map.of("action", "DELIVER", "expectedVersion", 1, "requestId", UUID.randomUUID(), "pin", pin))
                .andExpect(status().isOk());
        mvc.perform(get(lookup).header(AUTHORIZATION, token(owner))).andExpect(status().isNotFound());
        for (long participant : List.of(owner, rider)) {
            history(assignment, participant, 0, 20).andExpect(status().isNotFound());
            send(assignment, participant, key, PRIVATE_TEXT).andExpect(status().isNotFound());
        }
        assertThat(events()).filteredOn(event -> event.eventType().equals("message.created")).hasSize(1);
    }

    @Test
    void waitingReadsAndWritesRecheckTheReservationAndSameRiderStartsAnEmptyThread() throws Exception {
        var key = UUID.randomUUID();
        send(assignment, rider, key, PRIVATE_TEXT).andExpect(status().isOk());
        String ownerToken = token(owner);
        String riderToken = token(rider);
        String adminToken = token(actor(UserRole.ADMIN));
        try (var pool = Executors.newFixedThreadPool(2)) {
            var requests = new TransactionTemplate(transactions).execute(transaction -> {
                jdbc.sql("SELECT id FROM orders WHERE id = :id FOR UPDATE").param("id", order).query(Long.class).single();
                var read = pool.submit(() -> mvc.perform(get(path(assignment)).header(AUTHORIZATION, ownerToken))
                        .andReturn().getResponse().getStatus());
                var write = pool.submit(() -> postAs(path(assignment), riderToken,
                        Map.of("clientMessageId", UUID.randomUUID(), "text", PRIVATE_TEXT))
                        .andReturn().getResponse().getStatus());
                await().atMost(Duration.ofSeconds(8)).until(() -> jdbc.sql("""
                        SELECT count(*) = 2 FROM pg_stat_activity
                        WHERE datname = current_database() AND wait_event_type = 'Lock'
                            AND query ILIKE '%orders%for%update%'
                        """).query(Boolean.class).single());
                assertThatCode(() -> postAs("/orders/" + order + "/actions", adminToken,
                        Map.of("action", "UNASSIGN", "requestId", UUID.randomUUID(),
                                "expectedVersion", 2, "reason", "Reasignación sintética"))
                        .andExpect(status().isOk())).doesNotThrowAnyException();
                return List.of(read, write);
            });
            assertThat(requests.getFirst().get(15, TimeUnit.SECONDS)).isEqualTo(404);
            assertThat(requests.getLast().get(15, TimeUnit.SECONDS)).isEqualTo(404);
        }

        UUID replacement = assign(3);
        assertThat(replacement).isNotEqualTo(assignment);
        for (long participant : List.of(owner, rider)) {
            history(assignment, participant, 0, 20).andExpect(status().isNotFound());
            send(assignment, participant, key, PRIVATE_TEXT).andExpect(status().isNotFound());
            history(replacement, participant, 0, 20).andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
        }
        send(replacement, rider, key, "Nuevo hilo").andExpect(status().isOk()).andExpect(jsonPath("$.sequence").value(1));
        assertThat(events()).extracting(OrderEvent::eventType).containsExactly(
                "dispatch.assignment-accepted", "message.created", "dispatch.assignment-accepted", "message.created");
    }

    @Test
    void validatesBoundedInputAndKeepsRetriesAvailableAtTheThreadLimit(CapturedOutput output) throws Exception {
        var key = UUID.randomUUID();
        for (String invalid : List.of("", " \n\t\u00a0", "A\u0000B", "a".repeat(1001))) {
            send(assignment, owner, key, invalid).andExpect(status().isBadRequest());
        }
        for (String invalid : List.of("", "null", "{\"text\":true}", """
                {"clientMessageId":"00000000-0000-4000-8000-000000000022","text":"%s","text":"otro"}
                """.formatted(PRIVATE_TEXT), """
                {"clientMessageId":"00000000-0000-4000-8000-000000000022","text":"%s","actorId":42}
                """.formatted(PRIVATE_TEXT), "{}{}")) {
            mvc.perform(post(path(assignment)).header(AUTHORIZATION, token(owner)).contentType(APPLICATION_JSON)
                            .content(invalid)).andExpect(status().isBadRequest())
                    .andExpect(content().string(not(containsString(PRIVATE_TEXT))));
        }
        mvc.perform(post(path(assignment)).header(AUTHORIZATION, token(owner)).contentType(APPLICATION_JSON)
                        .content(PRIVATE_TEXT.repeat(800))).andExpect(status().isPayloadTooLarge());
        history(assignment, owner, -1, 20).andExpect(status().isBadRequest());
        history(assignment, owner, 501, 20).andExpect(status().isBadRequest());
        history(assignment, owner, 0, 101).andExpect(status().isBadRequest());
        assertThat(events()).hasSize(1);
        var text = "🚲".repeat(1000);
        send(assignment, owner, key, text).andExpect(status().isOk()).andExpect(jsonPath("$.text").value(text));
        jdbc.sql("""
                INSERT INTO assignment_message
                    (assignment_id, sequence, message_id, actor_id, client_message_id, sender, message_text, created_at)
                SELECT :assignment, seq, gen_random_uuid(), :rider, gen_random_uuid(), 'RIDER', 'Prueba', clock_timestamp()
                FROM generate_series(2, 500) seq
                """).param("assignment", assignment).param("rider", rider).update();
        send(assignment, rider, UUID.randomUUID(), PRIVATE_TEXT).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("messaging.thread-full"));
        send(assignment, owner, key, text).andExpect(status().isOk()).andExpect(jsonPath("$.sequence").value(1));
        assertThat(events()).hasSize(2);
        assertThat(output.getAll().contains(PRIVATE_TEXT) || output.getAll().contains(text))
                .as("El log no contiene los textos enviados").isFalse();
    }

    @Test
    void rollsBackTheMessageAndItsSequenceIfTheOutboxFails(CapturedOutput output) throws Exception {
        var key = UUID.randomUUID();
        jdbc.sql("""
                ALTER TABLE order_event_outbox ADD CONSTRAINT msg03_test_reject
                CHECK (envelope->>'eventType' <> 'message.created') NOT VALID
                """).update();
        try {
            send(assignment, owner, key, PRIVATE_TEXT).andExpect(status().isInternalServerError())
                    .andExpect(header().string(CACHE_CONTROL, "no-store"))
                    .andExpect(jsonPath("$.code").value("messaging.failed"));
            history(assignment, rider, 0, 20).andExpect(jsonPath("$.items").isEmpty());
            assertThat(events()).hasSize(1);
        } finally {
            jdbc.sql("ALTER TABLE order_event_outbox DROP CONSTRAINT msg03_test_reject").update();
        }
        send(assignment, owner, key, PRIVATE_TEXT).andExpect(status().isOk()).andExpect(jsonPath("$.sequence").value(1));
        assertThat(events()).extracting(OrderEvent::eventSequence).containsExactly(1L, 2L);
        String logs = output.getAll();
        assertThat(logs.contains(PRIVATE_TEXT) || logs.contains("msg03_test_reject") || logs.contains(key.toString()))
                .as("El log no contiene el texto, el identificador de cliente ni el detalle de PostgreSQL").isFalse();
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "EVT01_KAFKA_HOME", matches = ".+")
    void relaysOnlyTheOpaqueMessageReferenceWithKafkaAfterWritingOffline(@TempDir Path temp) throws Exception {
        var key = UUID.randomUUID();
        JsonNode message = body(send(assignment, owner, key, PRIVATE_TEXT).andExpect(status().isOk()));
        int pending = jdbc.sql("SELECT count(*) FROM order_event_outbox WHERE published_at IS NULL")
                .query(Integer.class).single();
        try (var broker = new LocalKafka(temp)) {
            broker.start();
            broker.createTopic();
            var producer = broker.producerFactory();
            var metrics = new SimpleMeterRegistry();
            try {
                var relay = new OrderEventRelay(outbox, new KafkaTemplate<>(producer), transactions, metrics);
                for (int count = 0; count < pending; count++) {
                    assertThat(relay.publishNext()).isTrue();
                }
                assertThat(relay.publishNext()).isFalse();
                var records = broker.readRecords(pending).stream()
                        .filter(record -> record.key().equals(Long.toString(order))).toList();
                assertThat(records).hasSize(2);
                assertThat(records.getLast().value()).doesNotContain(PRIVATE_TEXT, key.toString());
                assertThat(records.stream().map(record -> eventJson.read(record.value())).toList()).isEqualTo(events());
                assertThat(eventJson.read(records.getLast().value()).payload().toString()).isEqualTo(payloadFor(message));
            } finally {
                producer.destroy();
                metrics.close();
            }
        }
    }

    private UUID assign(long version) throws Exception {
        String offer = body(postAs(ORDERS + order + "/offers", token(dispatcher),
                Map.of("requestId", UUID.randomUUID(), "expectedVersion", version, "riderId", Long.toString(rider)))
                .andExpect(status().isCreated())).path("offerId").stringValue();
        return UUID.fromString(body(postAs("/api/v1/rider/offers/" + offer + "/actions", token(rider), command("ACCEPT", 0))
                .andExpect(status().isOk())).path("assignmentId").stringValue());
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
                grantRider(id);
            }
            case EMPLOYEE -> {
                jdbc.sql("INSERT INTO employee (id, is_boss, restaurant_id) VALUES (:id, false, :site)")
                        .param("site", site).param("id", id).update();
                jdbc.sql("""
                        INSERT INTO restaurant_membership (id, user_id, restaurant_id, role)
                        VALUES (gen_random_uuid(), :id, :site, 'DISPATCHER')
                        """).param("id", id).param("site", site).update();
            }
        }
        return id;
    }

    private void grantRider(long id) {
        jdbc.sql("INSERT INTO global_role_grant (id, user_id, role) VALUES (gen_random_uuid(), :id, 'RIDER')")
                .param("id", id).update();
    }

    private List<OrderEvent> events() {
        return jdbc.sql("SELECT envelope::text FROM order_event_outbox WHERE aggregate_id = :order ORDER BY event_sequence")
                .param("order", Long.toString(order)).query(String.class).list().stream().map(eventJson::read).toList();
    }

    private String payloadFor(JsonNode message) {
        return json.createObjectNode().put("messageId", message.path("messageId").stringValue()).toString();
    }

    private String token(long id) {
        return "Bearer " + jwt.generateToken(users.findById(id).orElseThrow());
    }

    private ResultActions send(UUID id, long actor, UUID key, String text) throws Exception {
        return postAs(path(id), token(actor), Map.of("clientMessageId", key, "text", text));
    }

    private ResultActions history(UUID id, long actor, int after, int limit) throws Exception {
        return mvc.perform(get(path(id)).header(AUTHORIZATION, token(actor))
                .param("after", Integer.toString(after)).param("limit", Integer.toString(limit)));
    }

    private ResultActions postAs(String path, String token, Map<String, ?> request) throws Exception {
        return mvc.perform(post(path).header(AUTHORIZATION, token).contentType(APPLICATION_JSON)
                .content(json.writeValueAsBytes(request)));
    }

    private JsonNode body(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsByteArray());
    }

    private String path(UUID id) {
        return ASSIGNMENTS + id + "/messages";
    }

    private Map<String, ?> command(String action, long version) {
        return Map.of("action", action, "requestId", UUID.randomUUID(), "expectedVersion", version);
    }
}
