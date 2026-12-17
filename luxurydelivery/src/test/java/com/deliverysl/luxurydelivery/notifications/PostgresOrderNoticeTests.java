package com.deliverysl.luxurydelivery.notifications;

import com.deliverysl.luxurydelivery.events.LocalKafka;
import com.deliverysl.luxurydelivery.events.OrderEventInbox;
import com.deliverysl.luxurydelivery.notifications.service.OrderNoticeService;
import com.deliverysl.luxurydelivery.security.jwt.access.JwtProvider;
import com.deliverysl.luxurydelivery.user.model.UserRole;
import com.deliverysl.luxurydelivery.user.repository.UserRepository;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static com.deliverysl.luxurydelivery.events.OrderEvent.TOPIC;
import static com.deliverysl.luxurydelivery.events.OrderEventInbox.Result.*;
import static com.deliverysl.luxurydelivery.notifications.service.OrderNoticeConsumer.GROUP;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.*;
import static org.awaitility.Awaitility.await;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.http.HttpHeaders.CACHE_CONTROL;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@EnabledIfSystemProperty(named = "msg01.postgres.tests", matches = "true")
@ActiveProfiles({"postgres", "events", "notifications"})
@SpringBootTest(properties = {"jwt.secret=local-test-signing-key-not-for-runtime", "app.events.poll-delay-ms=3600000"})
@AutoConfigureMockMvc
@DirtiesContext
class PostgresOrderNoticeTests {
    private static final String PATH = "/api/v1/notifications";
    private static final Path FIXTURES = Path.of("../contracts/fixtures");

    @TempDir static Path kafkaDir;
    private static LocalKafka kafka;

    @Autowired private JdbcClient jdbc;
    @Autowired private OrderEventInbox inbox;
    @Autowired private OrderNoticeService notices;
    @Autowired private MockMvc mvc;
    @Autowired private JsonMapper json;
    @Autowired private JwtProvider jwt;
    @Autowired private UserRepository users;
    @Autowired private KafkaTemplate<String, String> producer;

    @DynamicPropertySource
    static void kafkaProperties(DynamicPropertyRegistry registry) throws Exception {
        if (System.getenv("EVT01_KAFKA_HOME") == null) {
            registry.add("spring.kafka.listener.auto-startup", () -> false);
            return;
        }
        kafka = new LocalKafka(kafkaDir);
        kafka.start();
        kafka.createTopic();
        var brokers = kafka.producerFactory().getConfigurationProperties().get("bootstrap.servers");
        registry.add("spring.kafka.bootstrap-servers", () -> brokers);
    }

    @AfterAll
    static void stopKafka() throws Exception {
        if (kafka != null) {
            kafka.close();
        }
    }

    @Test
    void appliesOnlyContiguousEventsInTheSameTransactionAndMatchesBothHttpFixturePages() throws Exception {
        long owner = client();
        long order = orderFor(owner);
        var records = recordsFor(order);

        assertThatIllegalStateException().isThrownBy(() -> receive(records.get(1))).withMessageContaining("sequence gap");
        assertThat(projectedCount(order)).isZero();
        assertThat(inboxCount(order)).isZero();

        var first = records.getFirst();
        assertThatIllegalStateException().isThrownBy(() -> inbox.receive(GROUP, first, event -> {
            notices.project(event);
            assertThat(projectedCount(order)).isOne();
            throw new IllegalStateException("rollback de prueba");
        })).withMessage("rollback de prueba");
        assertThat(projectedCount(order)).isZero();
        assertThat(inboxCount(order)).isZero();

        String invalidValue = first.value().replace("\"state\":\"PENDING\"", "\"state\":\"PENDING\",\"address\":\"synthetic\"");
        assertThat(receive(new ConsumerRecord<>(TOPIC, 0, 100, first.key(), invalidValue))).isEqualTo(QUARANTINED);
        assertThat(inboxCount(order)).isZero();

        assertThat(receive(first)).isEqualTo(APPLIED);
        assertThat(receive(first)).isEqualTo(DUPLICATE);
        assertThat(receive(records.get(1))).isEqualTo(APPLIED);
        assertThatIllegalStateException().isThrownBy(() -> receive(records.get(3))).withMessageContaining("sequence gap");
        records.subList(2, records.size()).forEach(record -> assertThat(receive(record)).isEqualTo(APPLIED));
        assertThat(inboxCount(order)).isEqualTo(7);
        assertThat(projectedCount(order)).isEqualTo(5);

        for (JsonNode fixture : json.readTree(FIXTURES.resolve("http.json").toFile())) {
            if (!fixture.path("operationId").asString().equals("listMyOrderNotices")) {
                continue;
            }
            var expected = (ObjectNode) fixture.path("response").path("body").deepCopy();
            expected.path("items").forEach(item -> ((ObjectNode) item).put("orderId", Long.toString(order))
                    .put("eventId", eventId(order, item.path("eventId").asString())));
            var response = mvc.perform(mine(owner).param("page", expected.path("page").asString())
                            .param("size", expected.path("size").asString()))
                    .andExpect(status().isOk()).andExpect(header().string(CACHE_CONTROL, "no-store"))
                    .andReturn().getResponse();
            assertThat(json.readTree(response.getContentAsByteArray())).isEqualTo(expected);
        }
    }

    @Test
    void onlyAnActiveClientCanReadTheirOwnActiveOrders() throws Exception {
        long owner = client();
        long anotherClient = client();
        long rider = user(UserRole.RIDER);
        jdbc.sql("INSERT INTO rider (id) VALUES (:id)").param("id", rider).update();
        jdbc.sql("INSERT INTO global_role_grant (id, user_id, role) VALUES (:grant, :rider, 'RIDER')")
                .param("grant", UUID.randomUUID()).param("rider", rider).update();
        long order = orderFor(owner);
        long otherOrder = orderFor(anotherClient);
        long inactiveOrder = orderFor(owner);
        for (long id : List.of(order, otherOrder, inactiveOrder)) {
            assertThat(receive(recordsFor(id).getFirst())).isEqualTo(APPLIED);
        }
        jdbc.sql("UPDATE orders SET active = false WHERE id = :id").param("id", inactiveOrder).update();

        mvc.perform(get(PATH)).andExpect(status().isUnauthorized());
        mvc.perform(mine(rider)).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("access.forbidden"));
        mvc.perform(mine(owner).param("page", "-1")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").exists());
        mvc.perform(mine(owner).param("size", "101")).andExpect(status().isBadRequest());
        mvc.perform(mine(owner).param("page", "2147483647")).andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty()).andExpect(jsonPath("$.hasNext").value(false));
        mvc.perform(mine(owner).param("clientId", Long.toString(anotherClient)).param("size", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].orderId").value(Long.toString(order)))
                .andExpect(jsonPath("$.hasNext").value(false));
        jdbc.sql("UPDATE orders SET client_id = :to WHERE id = :id").param("to", anotherClient).param("id", order).update();
        mvc.perform(mine(owner)).andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
        mvc.perform(mine(anotherClient)).andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].orderId").value(Long.toString(otherOrder)));

        var revokedClient = mine(owner);
        jdbc.sql("DELETE FROM user_roles WHERE user_id = :id").param("id", owner).update();
        mvc.perform(revokedClient).andExpect(status().isForbidden());

        var inactiveClient = mine(anotherClient);
        jdbc.sql("UPDATE usuario SET active = false WHERE id = :id").param("id", anotherClient).update();
        mvc.perform(inactiveClient).andExpect(status().isUnauthorized());
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "EVT01_KAFKA_HOME", matches = ".+")
    void kafkaListenerProjectsFixtureAndBrokerRedeliveryOnlyOnce() throws Exception {
        long owner = client();
        long order = orderFor(owner);
        var records = recordsFor(order);
        for (var record : records) {
            producer.send(TOPIC, 0, record.key(), record.value()).get(10, TimeUnit.SECONDS);
            producer.send(TOPIC, 0, record.key(), record.value()).get(10, TimeUnit.SECONDS);
        }
        long missing = jdbc.sql("SELECT nextval(pg_get_serial_sequence('orders', 'id'))").query(Long.class).single();
        var marker = recordsFor(missing).getFirst();
        producer.send(TOPIC, 0, marker.key(), marker.value()).get(10, TimeUnit.SECONDS);
        // A marker on the same partition proves the listener passed the final duplicate.
        await().atMost(Duration.ofSeconds(25)).untilAsserted(() -> {
            assertThat(inboxCount(missing)).isOne();
            assertThat(inboxCount(order)).isEqualTo(7);
            assertThat(projectedCount(order)).isEqualTo(5);
            assertThat(projectedCount(missing)).isZero();
        });
        mvc.perform(mine(owner)).andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(5));
    }

    private List<ConsumerRecord<String, String>> recordsFor(long order) {
        var records = new ArrayList<ConsumerRecord<String, String>>();
        String key = Long.toString(order);
        for (JsonNode fixture : json.readTree(FIXTURES.resolve("events.json").toFile())) {
            var value = (ObjectNode) fixture.path("value").deepCopy();
            value.put("aggregateId", key);
            value.put("eventId", eventId(order, value.path("eventId").asString()));
            records.add(new ConsumerRecord<>(TOPIC, 0, records.size(), key, value.toString()));
        }
        return records;
    }

    private static String eventId(long order, String fixtureId) {
        return UUID.nameUUIDFromBytes((order + ":" + fixtureId).getBytes(UTF_8)).toString();
    }

    private OrderEventInbox.Result receive(ConsumerRecord<String, String> record) {
        return inbox.receive(GROUP, record, notices::project);
    }

    private long client() {
        long id = user(UserRole.CLIENT);
        jdbc.sql("INSERT INTO client (id) VALUES (:id)").param("id", id).update();
        return id;
    }

    private long user(UserRole role) {
        long id = jdbc.sql("INSERT INTO usuario (username, active) VALUES (:name, true) RETURNING id")
                .param("name", "msg01-" + UUID.randomUUID()).query(Long.class).single();
        jdbc.sql("INSERT INTO user_roles VALUES (:id, :role)").param("id", id).param("role", role.ordinal()).update();
        return id;
    }

    private long orderFor(long owner) {
        return jdbc.sql("INSERT INTO orders (client_id, state_order, active, version) VALUES (:id, 'DELIVERED', true, 0) RETURNING id")
                .param("id", owner).query(Long.class).single();
    }

    private long projectedCount(long order) {
        return jdbc.sql("SELECT count(*) FROM customer_order_notice WHERE order_id = :id")
                .param("id", order).query(Long.class).single();
    }

    private long inboxCount(long order) {
        return jdbc.sql("SELECT count(*) FROM order_event_inbox WHERE consumer = :consumer AND aggregate_id = :id")
                .param("consumer", GROUP).param("id", Long.toString(order)).query(Long.class).single();
    }

    private MockHttpServletRequestBuilder mine(long user) {
        return get(PATH).header(AUTHORIZATION, "Bearer " + jwt.generateToken(users.findById(user).orElseThrow()));
    }
}
