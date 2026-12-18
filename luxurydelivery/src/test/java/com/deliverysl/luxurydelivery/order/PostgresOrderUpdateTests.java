package com.deliverysl.luxurydelivery.order;

import com.deliverysl.luxurydelivery.LuxurydeliveryApplication;
import com.deliverysl.luxurydelivery.events.LocalKafka;
import com.deliverysl.luxurydelivery.events.OrderEventInbox;
import com.deliverysl.luxurydelivery.order.repository.OrderUpdateCursorRepository;
import com.deliverysl.luxurydelivery.order.service.OrderUpdateConsumer;
import com.deliverysl.luxurydelivery.security.jwt.access.JwtProvider;
import com.deliverysl.luxurydelivery.user.repository.UserRepository;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static com.deliverysl.luxurydelivery.events.OrderEvent.TOPIC;
import static com.deliverysl.luxurydelivery.events.OrderEventInbox.Result.*;
import static com.deliverysl.luxurydelivery.order.service.OrderUpdateConsumer.GROUP;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.*;
import static org.awaitility.Awaitility.await;

@EnabledIfSystemProperty(named = "msg02.postgres.tests", matches = "true")
@ActiveProfiles({"postgres", "events", "order-updates"})
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "jwt.secret=local-test-signing-key-not-for-runtime", "app.events.poll-delay-ms=3600000"
})
@DirtiesContext
class PostgresOrderUpdateTests {
    @TempDir static Path kafkaDir;
    private static LocalKafka kafka;
    private static Object brokers;

    @LocalServerPort private int port;
    @Autowired private JdbcClient jdbc;
    @Autowired private OrderEventInbox inbox;
    @Autowired private OrderUpdateConsumer consumer;
    @Autowired private OrderUpdateCursorRepository cursors;
    @Autowired private KafkaTemplate<String, String> producer;
    @Autowired private JwtProvider jwt;
    @Autowired private UserRepository users;
    private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

    @DynamicPropertySource
    static void kafkaProperties(DynamicPropertyRegistry registry) throws Exception {
        if (System.getenv("EVT01_KAFKA_HOME") == null) {
            registry.add("spring.kafka.listener.auto-startup", () -> false);
            return;
        }
        kafka = new LocalKafka(kafkaDir);
        kafka.start();
        kafka.createTopic();
        var factory = kafka.producerFactory();
        brokers = factory.getConfigurationProperties().get("bootstrap.servers");
        factory.destroy();
        registry.add("spring.kafka.bootstrap-servers", () -> brokers);
    }

    @AfterAll
    static void stopKafka() throws Exception {
        if (kafka != null) {
            kafka.close();
        }
    }

    @Test
    void inboxRollsBackGapsAndFailuresAndSerializesConcurrentUpdatesOfTheSameSite() throws Exception {
        long site = site();
        long order = order(site);
        var first = event(order, 1, "order.created", "{\"state\":\"PENDING\"}");
        var afterMessage = event(order, 3, "order.state-changed", "{\"state\":\"IN_KITCHEN\"}");
        assertThatIllegalStateException().isThrownBy(() -> project(afterMessage)).withMessageContaining("sequence gap");
        assertThatIllegalStateException().isThrownBy(() -> inbox.receive(GROUP, first, event -> {
            consumer.project(event);
            assertThat(cursors.current(site)).isNotEmpty();
            throw new IllegalStateException("rollback");
        })).withMessage("rollback");
        assertThat(cursors.current(site)).isEmpty();
        assertThat(project(first)).isEqualTo(APPLIED);
        String old = cursors.current(site);
        assertThat(project(first)).isEqualTo(DUPLICATE);
        assertThat(project(event(order, 2, "message.created", "{\"messageId\":\"" + UUID.randomUUID() + "\"}")))
                .isEqualTo(APPLIED);
        assertThat(cursors.current(site)).isEqualTo(old);

        var other = event(order(site), 1, "order.created", "{\"state\":\"PENDING\"}");
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var connections = Executors.newFixedThreadPool(2)) {
            var earlier = connections.submit(() -> inbox.receive(GROUP, afterMessage, event -> {
                consumer.project(event);
                locked.countDown();
                awaitLatch(release);
            }));
            try {
                assertThat(locked.await(5, TimeUnit.SECONDS)).isTrue();
                var later = connections.submit(() -> project(other));
                await().atMost(Duration.ofSeconds(5)).until(() -> jdbc.sql("""
                        SELECT EXISTS (SELECT 1 FROM pg_stat_activity
                        WHERE wait_event_type = 'Lock' AND query LIKE 'INSERT INTO order_update_cursor%')
                        """).query(Boolean.class).single());
                assertThat(cursors.current(site)).isEqualTo(old);
                release.countDown();
                assertThat(earlier.get(5, TimeUnit.SECONDS)).isEqualTo(APPLIED);
                assertThat(later.get(5, TimeUnit.SECONDS)).isEqualTo(APPLIED);
            } finally {
                release.countDown();
            }
        }
        assertThat(cursors.current(site)).isNotEqualTo(old).isNotEmpty();
    }

    @Test
    void requiresSameOriginCookieAndOperationalMembershipAndStopsAfterRevocation() throws Exception {
        long site = site();
        long elsewhere = site();
        var cook = session(site, "KITCHEN");
        var dispatch = session(site, "DISPATCHER");
        var manager = session(site, "RESTAURANT_ADMIN");
        var otherManager = session(elsewhere, "RESTAURANT_ADMIN");
        var support = session(site, "SUPPORT");
        var platform = session(null, "PLATFORM_ADMIN");

        assertStatus(request(port, site, cook).setHeader("Sec-Fetch-Site", "same-site"), 403);
        assertStatus(request(port, site, cook).header("Origin", "http://localhost:9999"), 403);
        assertStatus(request(port, site, cook).setHeader("Sec-Fetch-Site", "none"), 403);
        assertStatus(request(port, site, null).header("Authorization",
                "Bearer " + jwt.generateToken(users.findById(cook.userId()).orElseThrow())), 401);
        assertStatus(request(port, site, otherManager), 403);
        assertStatus(request(port, site, support), 403);
        assertStatus(request(port, site, platform), 403);
        try (var stream = open(request(port, site, cook));
             var dispatchStream = open(request(port, site, dispatch));
             var managerStream = open(request(port, site, manager))) {
            assertThat(stream.frame()).isEqualTo("retry:5000\nid:\nevent:orders-invalidated\ndata: {}");
            assertThat(dispatchStream.frame()).isEqualTo("retry:5000\nid:\nevent:orders-invalidated\ndata: {}");
            assertThat(managerStream.frame()).isEqualTo("retry:5000\nid:\nevent:orders-invalidated\ndata: {}");
            jdbc.sql("DELETE FROM restaurant_membership WHERE user_id = :user").param("user", cook.userId()).update();
            jdbc.sql("UPDATE usuario SET account_non_locked = false WHERE id = :user").param("user", dispatch.userId()).update();
            var logout = HttpRequest.newBuilder(base(port).resolve("/auth/session/logout"))
                    .header("Cookie", manager.cookie()).header("X-Session-Request", "1")
                    .POST(HttpRequest.BodyPublishers.noBody()).build();
            assertThat(http.send(logout, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(204);
            assertThat(project(event(order(site), 1, "order.created", "{\"state\":\"PENDING\"}"))).isEqualTo(APPLIED);
            assertThat(stream.frame()).isNull();
            assertThat(dispatchStream.frame()).isNull();
            assertThat(managerStream.frame()).isNull();
            assertStatus(request(port, site, cook), 403);
            assertStatus(request(port, site, dispatch), 401);
            assertStatus(request(port, site, manager), 401);
        }
    }

    @Test
    void enforcesPerAccountLimitAndReleasesAClosedConnection() throws Exception {
        long site = site();
        var cook = session(site, "KITCHEN");
        try (var first = open(request(port, site, cook));
             var second = open(request(port, site, cook));
             var third = open(request(port, site, cook));
             var fourth = open(request(port, site, cook))) {
            assertStatus(request(port, site, cook), 429);
            first.close();
            // After a TCP FIN, the following write may be the one that observes the reset.
            await().atMost(Duration.ofSeconds(26)).untilAsserted(() -> {
                try (var replacement = open(request(port, site, cook))) {
                    assertThat(replacement.frame()).contains("event:orders-invalidated");
                }
            });
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "EVT01_KAFKA_HOME", matches = ".+")
    void twoReplicasSeeOneKafkaProjectionAndResumeFromTheLatestCursor() throws Exception {
        long site = site();
        long elsewhere = site();
        long order = order(site);
        var cook = session(site, "KITCHEN");
        var manager = session(site, "RESTAURANT_ADMIN");
        var otherManager = session(elsewhere, "RESTAURANT_ADMIN");
        try (var replica = new SpringApplicationBuilder(LuxurydeliveryApplication.class)
                .profiles("postgres", "events", "order-updates")
                .run("--server.port=0", "--spring.kafka.bootstrap-servers=" + brokers,
                        "--jwt.secret=local-test-signing-key-not-for-runtime", "--app.events.poll-delay-ms=3600000")) {
            int replicaPort = replica.getEnvironment().getRequiredProperty("local.server.port", Integer.class);
            try (var first = open(request(port, site, cook));
                 var second = open(request(replicaPort, site, manager));
                 var other = open(request(replicaPort, elsewhere, otherManager))) {
                assertThat(first.frame()).contains("event:orders-invalidated");
                assertThat(second.frame()).contains("event:orders-invalidated");
                assertThat(other.frame()).contains("event:orders-invalidated");
                var firstEvent = event(order, 1, "order.created", "{\"state\":\"PENDING\"}");
                publish(firstEvent);
                String update = first.frame();
                String cursor = cursors.current(site);
                assertThat(update).isEqualTo("id:" + cursor + "\nevent:orders-invalidated\ndata: {}");
                assertThat(second.frame()).isEqualTo(update);

                publish(firstEvent);
                publish(event(order, 2, "message.created", "{\"messageId\":\"" + UUID.randomUUID() + "\"}"));
                await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> assertThat(jdbc.sql("""
                        SELECT count(*) FROM order_event_inbox WHERE consumer = :consumer AND aggregate_id = :order
                        """).param("consumer", GROUP).param("order", Long.toString(order)).query(Long.class).single()).isEqualTo(2));
                assertThat(cursors.current(site)).isEqualTo(cursor);
                assertThat(other.frame()).isEqualTo(":heartbeat");
                try (var resumed = open(request(replicaPort, site, manager).header("Last-Event-ID", cursor));
                     var stale = open(request(port, site, cook).header("Last-Event-ID", UUID.randomUUID().toString()))) {
                    assertThat(resumed.frame()).isEqualTo("retry:5000\n:heartbeat");
                    assertThat(stale.frame()).isEqualTo("retry:5000\n" + update);
                }
                replica.close();
                assertThat(second.invalidation()).isNull();
                assertThat(other.invalidation()).isNull();
                publish(event(order, 3, "dispatch.assignment-accepted", "{\"assignmentId\":\"" + UUID.randomUUID() + "\"}"));
                assertThat(first.invalidation()).startsWith("id:").endsWith("\nevent:orders-invalidated\ndata: {}").isNotEqualTo(update);
            }
        }
    }

    private OrderEventInbox.Result project(ConsumerRecord<String, String> record) {
        return inbox.receive(GROUP, record, consumer::project);
    }

    private void publish(ConsumerRecord<String, String> record) throws Exception {
        producer.send(TOPIC, record.partition(), record.key(), record.value()).get(10, TimeUnit.SECONDS);
    }

    private static ConsumerRecord<String, String> event(long order, long sequence, String type, String payload) {
        String envelope = """
                {"eventId":"%s","eventType":"%s","schemaVersion":1,"aggregateId":"%s","aggregateVersion":0,
                 "eventSequence":%d,"occurredAt":"2026-01-01T00:00:00Z","correlationId":"%s","payload":%s}
                """.formatted(UUID.randomUUID(), type, order, sequence, UUID.randomUUID(), payload);
        return new ConsumerRecord<>(TOPIC, 0, sequence, Long.toString(order), envelope);
    }

    private long site() {
        return jdbc.sql("INSERT INTO restaurant (name, rating, active) VALUES ('MSG-02', 0, true) RETURNING id")
                .query(Long.class).single();
    }

    private long order(long site) {
        return jdbc.sql("INSERT INTO orders (restaurant_id, state_order, active, version) VALUES (:site, 'PENDING', true, 0) RETURNING id")
                .param("site", site).query(Long.class).single();
    }

    private Session session(Long site, String role) {
        long user = jdbc.sql("INSERT INTO usuario (username, active) VALUES (:name, true) RETURNING id")
                .param("name", "msg02-" + UUID.randomUUID()).query(Long.class).single();
        jdbc.sql("INSERT INTO employee (id, is_boss, restaurant_id) VALUES (:user, false, :site)")
                .param("user", user).param("site", site).update();
        if (site == null) {
            jdbc.sql("INSERT INTO global_role_grant VALUES (:id, :user, :role)")
                    .param("id", UUID.randomUUID()).param("user", user).param("role", role).update();
        } else {
            jdbc.sql("INSERT INTO restaurant_membership VALUES (:id, :user, :site, :role)")
                    .param("id", UUID.randomUUID()).param("user", user).param("site", site).param("role", role).update();
        }
        String token = "web." + UUID.randomUUID();
        jdbc.sql("INSERT INTO refresh_token (user_id, token, expiry_date) VALUES (:user, :token, now() + interval '1 hour')")
                .param("user", user).param("token", token).update();
        return new Session(user, "luxury_session=" + token);
    }

    private static URI base(int port) {
        return URI.create("http://127.0.0.1:" + port);
    }

    private static HttpRequest.Builder request(int port, long site, Session session) {
        var request = HttpRequest.newBuilder(base(port).resolve("/auth/session/order-updates/" + site))
                .timeout(Duration.ofSeconds(8)).header("Accept", "text/event-stream").header("Sec-Fetch-Site", "same-origin");
        return session == null ? request : request.header("Cookie", session.cookie());
    }

    private void assertStatus(HttpRequest.Builder request, int status) throws Exception {
        var response = http.send(request.build(), HttpResponse.BodyHandlers.ofInputStream());
        try (var body = response.body()) {
            assertThat(response.statusCode()).isEqualTo(status);
        }
    }

    private Stream open(HttpRequest.Builder request) throws Exception {
        var response = http.send(request.build(), HttpResponse.BodyHandlers.ofInputStream());
        var stream = new Stream(response.body());
        if (response.statusCode() != 200) {
            stream.close();
        }
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Content-Type")).contains("text/event-stream");
        assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
        return stream;
    }

    private static void awaitLatch(CountDownLatch latch) {
        try {
            assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(error);
        }
    }

    private record Session(long userId, String cookie) {}

    private record Stream(InputStream body, BufferedReader reader) implements AutoCloseable {
        Stream(InputStream body) {
            this(body, new BufferedReader(new InputStreamReader(body, UTF_8)));
        }

        String frame() throws Exception {
            var read = new FutureTask<String>(() -> {
                var lines = new StringBuilder();
                for (String line; (line = reader.readLine()) != null && !line.isEmpty();) {
                    if (!lines.isEmpty()) {
                        lines.append('\n');
                    }
                    lines.append(line);
                }
                return lines.isEmpty() ? null : lines.toString();
            });
            Thread.startVirtualThread(read);
            return read.get(14, TimeUnit.SECONDS);
        }

        String invalidation() throws Exception {
            String next;
            do {
                next = frame();
            } while (next != null && !next.contains("event:orders-invalidated"));
            return next;
        }

        @Override
        public void close() throws Exception {
            body.close();
        }
    }
}
