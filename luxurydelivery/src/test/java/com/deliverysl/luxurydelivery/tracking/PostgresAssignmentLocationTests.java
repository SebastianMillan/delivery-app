package com.deliverysl.luxurydelivery.tracking;

import com.deliverysl.luxurydelivery.dispatch.repository.DispatchRepository;
import com.deliverysl.luxurydelivery.security.jwt.access.JwtProvider;
import com.deliverysl.luxurydelivery.tracking.service.AssignmentLocationExpiry;
import com.deliverysl.luxurydelivery.user.model.UserRole;
import com.deliverysl.luxurydelivery.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static com.deliverysl.luxurydelivery.user.model.UserRole.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.http.HttpHeaders.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@EnabledIfSystemProperty(named = "geo02.postgres.tests", matches = "true")
@ActiveProfiles({"postgres", "dispatch", "delivery-proof", "assignment-tracking"})
@SpringBootTest(properties = {
        "jwt.secret=local-test-signing-key-not-for-runtime",
        "app.dispatch.pin-secret=cmFuZG9tLXRlc3Qta2V5LW5vdC1mb3ItcnVudGltZS0=",
        "app.dispatch.expiry-delay-ms=3600000",
        "spring.jpa.show-sql=false"
})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ExtendWith(OutputCaptureExtension.class)
class PostgresAssignmentLocationTests {
    private static final String ASSIGNMENTS = "/api/v1/assignments/";
    private static final String ORDERS = "/api/v1/orders/";
    private static final double LAT = 36.1257893;
    private static final double LON = -6.2509876;
    // Virtual time for a full synthetic tracking run without sleeps or real GPS.
    private static final Instant START = Instant.parse("2030-01-15T12:45:00Z");

    @Autowired private JdbcClient jdbc;
    @Autowired private MockMvc mvc;
    @Autowired private JwtProvider jwt;
    @Autowired private UserRepository users;
    @Autowired private JsonMapper json;
    @Autowired private PlatformTransactionManager transactions;
    @Autowired private AssignmentLocationExpiry expiry;
    @Autowired private DispatchRepository dispatch;
    @Autowired private ScenarioClock clock;

    private long site;
    private long owner;
    private long rider;
    private long dispatcher;
    private long order;
    private UUID assignment;

    @BeforeEach
    void fixture() throws Exception {
        clock.set(START);
        site = jdbc.sql("""
                INSERT INTO restaurant (name, active, rating, location, delivery_postal_code, delivery_pickup_address)
                VALUES ('Sede seguimiento', true, 0, 'Sevilla', '41001', 'Sede sintética') RETURNING id
                """).query(Long.class).single();
        owner = actor(CLIENT);
        rider = actor(RIDER);
        dispatcher = actor(EMPLOYEE);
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
    void simulatesAMinuteAtTheAgreedRateAndExpiresOnlyThePosition(CapturedOutput output) throws Exception {
        pickup();
        lookup(owner).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("UNAVAILABLE"));
        long start = System.nanoTime();
        Map<String, ?> last = null;
        for (int sequence = 1; sequence <= 12; sequence++) {
            clock.set(START.plusSeconds(5L * (sequence - 1)));
            last = sample(sequence, clock.instant(), LAT + sequence / 1000.0);
            send(rider, last).andExpect(status().isNoContent()).andExpect(header().string(CACHE_CONTROL, "no-store"))
                    .andExpect(content().string(""));
            lookup(owner).andExpect(status().isOk()).andExpect(header().string(CACHE_CONTROL, "no-store"))
                    .andExpect(jsonPath("$.position.sequence").value(sequence)).andExpect(jsonPath("$.ageSeconds").value(0))
                    .andExpect(jsonPath("$.status").value("CURRENT"));
        }
        System.out.printf("GEO-02 simulator: 12 PUT + 12 GET over a virtual minute in %d ms%n",
                Duration.ofNanos(System.nanoTime() - start).toMillis());
        long samples = rows(assignment);
        assertThat(samples).isEqualTo(1);
        var acceptedAt = clock.instant();
        clock.set(acceptedAt.plusSeconds(30));
        read(assignment, rider).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("LAST_KNOWN"))
                .andExpect(jsonPath("$.ageSeconds").value(30));
        clock.set(acceptedAt.plusSeconds(61));
        send(rider, last).andExpect(status().isNoContent());
        clock.set(acceptedAt.plusSeconds(600));
        lookup(owner).andExpect(jsonPath("$.position").value(nullValue())).andExpect(jsonPath("$.ageSeconds").value(nullValue()))
                .andExpect(jsonPath("$.status").value("UNAVAILABLE"));
        expiry.expire();
        assertThat(jdbc.sql("""
                SELECT sequence = 12 AND latitude IS NULL AND longitude IS NULL AND accuracy_meters IS NULL
                FROM assignment_location WHERE assignment_id = :id
                """).param("id", assignment).query(Boolean.class).single()).isTrue();
        send(rider, last).andExpect(status().isConflict());
        send(rider, sample(11, clock.instant(), LAT)).andExpect(status().isConflict());
        send(rider, sample(13, clock.instant(), LAT)).andExpect(status().isNoContent());
        assertThat(rows(assignment)).isEqualTo(1);
        assertThat(jdbc.sql("SELECT envelope->>'eventType' FROM order_event_outbox WHERE aggregate_id = :order ORDER BY event_sequence")
                .param("order", Long.toString(order)).query(String.class).list())
                .containsExactly("dispatch.assignment-accepted", "order.state-changed");
        assertThat(output.getAll()).doesNotContain(Double.toString(LAT), Double.toString(LON));
    }

    @Test
    void serializesConcurrentRetriesAndRejectsChangedOrOutOfOrderSamples() throws Exception {
        pickup();
        var first = sample(10, START, LAT);
        var barrier = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var requests = pool.invokeAll(List.of(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                return send(rider, first).andReturn().getResponse().getStatus();
            }, () -> {
                barrier.await(10, TimeUnit.SECONDS);
                return send(rider, first).andReturn().getResponse().getStatus();
            }), 15, TimeUnit.SECONDS);
            for (var request : requests) {
                assertThat(request.get()).isEqualTo(204);
            }
        }
        send(rider, sample(10, START, LAT + 1)).andExpect(status().isConflict());
        send(rider, sample(9, START.plusSeconds(1), LAT)).andExpect(status().isConflict());
        send(rider, sample(11, START, LAT)).andExpect(status().isConflict());
        var next = sample(11, START.plusSeconds(1), LAT + 1);
        clock.set(START.plusSeconds(1));
        send(rider, next).andExpect(status().isTooManyRequests()).andExpect(header().string(RETRY_AFTER, "5"));
        clock.set(START.plusSeconds(5));
        send(rider, next).andExpect(status().isNoContent());
        send(rider, first).andExpect(status().isConflict());
        read(assignment, owner).andExpect(jsonPath("$.position.sequence").value(11))
                .andExpect(jsonPath("$.position.latitude").value(LAT + 1));
        assertThat(rows(assignment)).isEqualTo(1);
    }

    @Test
    void scopesBothReadsAndWritesAndDeletesTheRowOnRealDelivery() throws Exception {
        long otherClient = actor(CLIENT);
        long otherRider = actor(RIDER);
        var first = sample(1, START, LAT);
        mvc.perform(get(path(assignment))).andExpect(status().isUnauthorized());
        mvc.perform(put(path(assignment)).contentType(APPLICATION_JSON).content("{}")).andExpect(status().isUnauthorized());
        lookup(owner).andExpect(status().isNotFound());
        read(assignment, rider).andExpect(status().isNotFound());
        send(rider, first).andExpect(status().isNotFound());
        pickup();
        send(rider, first).andExpect(status().isNoContent());
        lookup(otherClient).andExpect(status().isNotFound());
        read(assignment, otherClient).andExpect(status().isNotFound());
        read(assignment, otherRider).andExpect(status().isNotFound());
        send(otherRider, first).andExpect(status().isNotFound());
        send(owner, first).andExpect(status().isForbidden());
        lookup(rider).andExpect(status().isForbidden());
        read(assignment, dispatcher).andExpect(status().isForbidden());
        send(dispatcher, first).andExpect(status().isForbidden());
        String oldToken = token(rider);
        jdbc.sql("DELETE FROM global_role_grant WHERE user_id = :id AND role = 'RIDER'").param("id", rider).update();
        mvc.perform(get(path(assignment)).header(AUTHORIZATION, oldToken)).andExpect(status().isForbidden());
        putAs(assignment, oldToken, json.writeValueAsString(first)).andExpect(status().isForbidden());
        grantRider(rider);
        String pin = body(mvc.perform(get(ORDERS + order + "/delivery-pin").header(AUTHORIZATION, token(owner))))
                .path("pin").stringValue();
        postAs(ASSIGNMENTS + assignment + "/actions", rider,
                Map.of("action", "DELIVER", "expectedVersion", 1, "requestId", UUID.randomUUID(), "pin", pin))
                .andExpect(status().isOk());
        assertThat(rows(assignment)).isZero();
        lookup(owner).andExpect(status().isNotFound());
        read(assignment, owner).andExpect(status().isNotFound());
        read(assignment, rider).andExpect(status().isNotFound());
        send(rider, first).andExpect(status().isNotFound());
    }

    @Test
    void waitingReadsAndWritesRevalidateTheReservationAfterTheOrderLock() throws Exception {
        pickup();
        var first = sample(1, START, LAT);
        send(rider, first).andExpect(status().isNoContent());
        clock.set(START.plusSeconds(5));
        String ownerToken = token(owner);
        String riderToken = token(rider);
        String next = json.writeValueAsString(sample(2, clock.instant(), LAT));
        try (var pool = Executors.newFixedThreadPool(2)) {
            var requests = new TransactionTemplate(transactions).execute(transaction -> {
                jdbc.sql("SELECT id FROM orders WHERE id = :id FOR UPDATE").param("id", order).query(Long.class).single();
                var read = pool.submit(() -> mvc.perform(get(path(assignment)).header(AUTHORIZATION, ownerToken))
                        .andReturn().getResponse().getStatus());
                var write = pool.submit(() -> putAs(assignment, riderToken, next).andReturn().getResponse().getStatus());
                await().atMost(Duration.ofSeconds(8)).until(() -> jdbc.sql("""
                        SELECT count(*) = 2 FROM pg_stat_activity
                        WHERE datname = current_database() AND wait_event_type = 'Lock'
                            AND query ILIKE '%orders%for%update%'
                        """).query(Boolean.class).single());
                // Isolate revocation from the order state: UNASSIGN cannot transition an order after pickup.
                dispatch.releaseForOrder(order);
                return List.of(read, write);
            });
            for (var request : requests) {
                assertThat(request.get(15, TimeUnit.SECONDS)).isEqualTo(404);
            }
        }
        assertThat(rows(assignment)).isZero();
        lookup(owner).andExpect(status().isNotFound());
    }

    @Test
    void cannotUploadASampleQueuedForThePreviousAssignment() throws Exception {
        String oldPath = path(assignment);
        postAs("/orders/" + order + "/actions", actor(ADMIN),
                Map.of("action", "UNASSIGN", "requestId", UUID.randomUUID(), "expectedVersion", 2, "reason", "Reasignación sintética"))
                .andExpect(status().isOk());
        assignment = assign(3);
        clock.set(START.plusSeconds(10));
        pickup();
        var queued = sample(1, START, LAT);
        mvc.perform(put(oldPath).header(AUTHORIZATION, token(rider)).contentType(APPLICATION_JSON)
                        .content(json.writeValueAsBytes(queued))).andExpect(status().isNotFound());
        send(rider, queued).andExpect(status().isUnprocessableContent());
        lookup(owner).andExpect(jsonPath("$.status").value("UNAVAILABLE"));
        send(rider, sample(1, clock.instant(), LAT)).andExpect(status().isNoContent());
    }

    @Test
    void rejectsMalformedOutOfRangeAndOversizedInputWithoutEchoingThePosition(CapturedOutput output) throws Exception {
        pickup();
        String valid = json.writeValueAsString(sample(1, START, LAT));
        for (String invalid : List.of(
                valid.replace(Double.toString(LAT), "91"),
                valid.replace(Double.toString(LAT), "90.000000000000000000001"),
                valid.replace(Double.toString(LAT), "\"36\""),
                valid.replace(Double.toString(LON), "-181"),
                valid.replace(Double.toString(LON), "1e400"),
                valid.replace(Double.toString(LON), "NaN"),
                valid.replace("\"accuracyMeters\":12", "\"accuracyMeters\":0"),
                valid.replace("\"accuracyMeters\":12", "\"accuracyMeters\":1001"),
                valid.replace("\"sequence\":1", "\"sequence\":9007199254740992"),
                valid.replace("\"sequence\":1", "\"sequence\":1.5"),
                valid.replace(START.toString(), "2030-01-15T12:45:00.0012Z"),
                valid.replace(START.toString(), "2030-01-15T12:45:00"),
                valid.replaceFirst("\\{", "{\"sequence\":2,"),
                valid.replaceFirst("\\{", "{\"actorId\":1,"),
                valid + "{}")) {
            putAs(assignment, token(rider), invalid).andExpect(status().isBadRequest())
                    .andExpect(header().string(CACHE_CONTROL, "no-store"))
                    .andExpect(content().string(not(containsString(Double.toString(LAT)))));
        }
        putAs(assignment, token(rider), valid + " ".repeat(1024)).andExpect(status().isPayloadTooLarge());
        mvc.perform(put(path(assignment)).header(AUTHORIZATION, token(rider)).queryParam("preview", "true")
                        .contentType(APPLICATION_JSON).content(valid)).andExpect(status().isBadRequest());
        send(rider, sample(1, START.plusSeconds(6), LAT)).andExpect(status().isUnprocessableContent());
        clock.set(START.plusSeconds(61));
        send(rider, sample(1, START, LAT)).andExpect(status().isUnprocessableContent());
        lookup(owner).andExpect(jsonPath("$.position").value(nullValue()));
        assertThat(rows(assignment)).isZero();
        assertThat(output.getAll()).doesNotContain(Double.toString(LAT), Double.toString(LON));
    }

    @Test
    void persistenceFailureDoesNotEchoThePositionOrConsumeItsSequence(CapturedOutput output) throws Exception {
        pickup();
        var first = sample(1, START, LAT);
        jdbc.sql("ALTER TABLE assignment_location ADD CONSTRAINT geo02_test_reject CHECK (sequence <> 1) NOT VALID")
                .update();
        try {
            send(rider, first).andExpect(status().isInternalServerError())
                    .andExpect(header().string(CACHE_CONTROL, "no-store"))
                    .andExpect(jsonPath("$.code").value("tracking.failed"))
                    .andExpect(content().string(not(containsString(Double.toString(LAT)))));
            assertThat(rows(assignment)).isZero();
        } finally {
            jdbc.sql("ALTER TABLE assignment_location DROP CONSTRAINT geo02_test_reject").update();
        }
        send(rider, first).andExpect(status().isNoContent());
        assertThat(output.getAll()).doesNotContain(Double.toString(LAT), Double.toString(LON), "geo02_test_reject");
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

    private UUID assign(long version) throws Exception {
        String offer = body(postAs(ORDERS + order + "/offers", dispatcher,
                Map.of("requestId", UUID.randomUUID(), "expectedVersion", version, "riderId", Long.toString(rider)))
                .andExpect(status().isCreated())).path("offerId").stringValue();
        return UUID.fromString(body(postAs("/api/v1/rider/offers/" + offer + "/actions", rider, command("ACCEPT"))
                .andExpect(status().isOk())).path("assignmentId").stringValue());
    }

    private void pickup() throws Exception {
        postAs(ASSIGNMENTS + assignment + "/actions", rider, command("PICK_UP")).andExpect(status().isOk());
    }

    private long rows(UUID id) {
        return jdbc.sql("SELECT count(*) FROM assignment_location WHERE assignment_id = :id")
                .param("id", id).query(Long.class).single();
    }

    private ResultActions lookup(long actor) throws Exception {
        return mvc.perform(get(ORDERS + order + "/tracking").header(AUTHORIZATION, token(actor)));
    }

    private ResultActions read(UUID id, long actor) throws Exception {
        return mvc.perform(get(path(id)).header(AUTHORIZATION, token(actor)));
    }

    private ResultActions send(long actor, Map<String, ?> sample) throws Exception {
        return putAs(assignment, token(actor), json.writeValueAsString(sample));
    }

    private ResultActions putAs(UUID id, String token, String payload) throws Exception {
        return mvc.perform(put(path(id)).header(AUTHORIZATION, token).contentType(APPLICATION_JSON).content(payload));
    }

    private ResultActions postAs(String route, long actor, Map<String, ?> request) throws Exception {
        return mvc.perform(post(route).header(AUTHORIZATION, token(actor)).contentType(APPLICATION_JSON)
                .content(json.writeValueAsBytes(request)));
    }

    private JsonNode body(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsByteArray());
    }

    private String token(long id) {
        return "Bearer " + jwt.generateToken(users.findById(id).orElseThrow());
    }

    private static Map<String, ?> sample(long sequence, Instant time, double latitude) {
        return Map.of("sequence", sequence, "sampledAt", time.toString(), "latitude", latitude, "longitude", LON,
                "accuracyMeters", 12);
    }

    private static String path(UUID id) {
        return ASSIGNMENTS + id + "/location";
    }

    private static Map<String, ?> command(String action) {
        return Map.of("action", action, "requestId", UUID.randomUUID(), "expectedVersion", 0);
    }

    @TestConfiguration
    static class TestTime {
        @Bean
        @Primary
        ScenarioClock scenarioClock() {
            return new ScenarioClock();
        }
    }

    static final class ScenarioClock implements InstantSource {
        private final AtomicReference<Instant> now = new AtomicReference<>(START);

        void set(Instant instant) {
            now.set(instant);
        }

        @Override
        public Instant instant() {
            return now.get();
        }
    }
}
