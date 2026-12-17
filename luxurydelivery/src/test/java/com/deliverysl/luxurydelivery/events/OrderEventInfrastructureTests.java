package com.deliverysl.luxurydelivery.events;

import com.deliverysl.luxurydelivery.config.OrderEventConfig;
import io.micrometer.core.instrument.binder.MeterBinder;
import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.Uuid;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static com.deliverysl.luxurydelivery.events.OrderEvent.TOPIC;
import static com.deliverysl.luxurydelivery.events.OrderEventInbox.Result.APPLIED;
import static com.deliverysl.luxurydelivery.events.OrderEventInbox.Result.DUPLICATE;
import static com.deliverysl.luxurydelivery.events.OrderEventInbox.Result.QUARANTINED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@EnabledIfEnvironmentVariable(named = "EVT01_PG_URL", matches = ".+")
class OrderEventInfrastructureTests {
    private static final String CONSUMER = "test-projection";
    private static final String LAG = "events.outbox.oldest.pending";
    private static final String FAILURES = "events.outbox.publish.failures";

    @TempDir
    Path tmp;

    @Test
    void persistsThroughBrokerOutageAndAppliesOrderedEffectsOnceAfterAnAckMarkFailure() throws Exception {
        var db = new DriverManagerDataSource(System.getenv("EVT01_PG_URL"),
                System.getenv("EVT01_PG_USER"), System.getenv("EVT01_PG_PASSWORD"));
        var admin = JdbcClient.create(db);
        String schema = "evt01_" + UUID.randomUUID().toString().replace("-", "");
        admin.sql("CREATE SCHEMA " + schema).update();
        try (var broker = new LocalKafka(tmp); var context = new AnnotationConfigApplicationContext()) {
            db.setSchema(schema);
            new ResourceDatabasePopulator(new ClassPathResource("db/migration/V20__order_event_delivery.sql")).execute(db);
            var jdbc = JdbcClient.create(db);
            jdbc.sql("CREATE TABLE checkout_stub (order_id text PRIMARY KEY)").update();
            jdbc.sql("CREATE TABLE projection_stub (event_sequence bigint NOT NULL)").update();
            context.getEnvironment().setActiveProfiles("postgres");
            context.registerBean(JdbcClient.class, () -> jdbc);
            context.registerBean(JsonMapper.class, () -> new JsonMapper());
            context.registerBean(PlatformTransactionManager.class, () -> new DataSourceTransactionManager(db));
            context.register(Transactions.class, OrderEventConfig.class);
            context.refresh();

            var factory = broker.producerFactory();
            var metrics = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
            try {
                context.getBean(MeterBinder.class).bindTo(metrics);
                var kafka = new KafkaTemplate<>(factory);
                verifyDelivery(context, jdbc, broker, kafka, metrics);
            } finally {
                metrics.close();
                factory.destroy();
            }
        } finally {
            db.setSchema("public");
            admin.sql("DROP SCHEMA " + schema + " CASCADE").update();
        }
    }

    private void verifyDelivery(AnnotationConfigApplicationContext context, JdbcClient jdbc, LocalKafka broker,
                                KafkaTemplate<String, String> kafka, PrometheusMeterRegistry metrics) throws Exception {
        var json = context.getBean(OrderEventJson.class);
        var outbox = context.getBean(OrderEventOutbox.class);
        var inbox = context.getBean(OrderEventInbox.class);
        var transactions = context.getBean(PlatformTransactionManager.class);
        var transaction = new TransactionTemplate(transactions);
        var relay = new OrderEventRelay(outbox, kafka, transactions, metrics);
        assertThat(metrics.get(FAILURES).counter().count()).isZero();
        var mapper = context.getBean(JsonMapper.class);
        var first = new OrderEvent(UUID.randomUUID(), "order.created", 1, "201", 0, 1, Instant.EPOCH,
                UUID.randomUUID(), mapper.createObjectNode().put("state", "PENDING"));
        var second = new OrderEvent(UUID.randomUUID(), "order.state-changed", 1, "201", 1, 2, Instant.EPOCH,
                UUID.randomUUID(), mapper.createObjectNode().put("state", "IN_KITCHEN"));

        assertThatThrownBy(() -> outbox.append(first)).isInstanceOf(IllegalTransactionStateException.class);
        transaction.executeWithoutResult(status -> {
            outbox.append(first);
            status.setRollbackOnly();
        });
        assertThat(count(jdbc, "order_event_outbox")).isZero();
        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> outbox.append(second)))
                .hasMessage("Previous order event is missing from outbox");

        broker.start();
        broker.createTopic();
        broker.stop();
        long stoppedAt = System.nanoTime();
        transaction.executeWithoutResult(status -> {
            jdbc.sql("INSERT INTO checkout_stub VALUES ('201')").update();
            outbox.append(first);
            outbox.append(second);
        });
        assertThatThrownBy(relay::publishNext).isInstanceOf(RuntimeException.class);
        assertThat(relay.publishNext()).isFalse();
        assertThat(count(jdbc, "checkout_stub")).isOne();
        assertThat(count(jdbc, "order_event_outbox WHERE published_at IS NULL")).isEqualTo(2);
        assertThat(count(jdbc, "order_event_outbox WHERE lease_token IS NOT NULL AND event_sequence = 1")).isOne();
        double outageLag = metrics.get(LAG).gauge().value();
        assertThat(outageLag).isPositive();
        assertThat(metrics.scrape())
                .containsPattern("(?m)^events_outbox_oldest_pending_seconds [0-9.]+$")
                .contains("events_outbox_publish_failures_total 1.0\n");

        broker.start();
        long brokerReadyAt = System.nanoTime();
        expireLease(jdbc);
        jdbc.sql("""
                CREATE FUNCTION reject_publish() RETURNS trigger LANGUAGE plpgsql
                AS $$ BEGIN RAISE EXCEPTION 'Test failure after Kafka ACK'; END; $$
                """).update();
        jdbc.sql("""
                CREATE TRIGGER reject_publish BEFORE UPDATE OF published_at ON order_event_outbox
                FOR EACH ROW EXECUTE FUNCTION reject_publish()
                """).update();
        assertThatThrownBy(relay::publishNext).hasMessageContaining("Test failure after Kafka ACK");
        assertThat(count(jdbc, "order_event_outbox WHERE published_at IS NULL")).isEqualTo(2);
        assertThat(relay.publishNext()).isFalse();

        jdbc.sql("DROP TRIGGER reject_publish ON order_event_outbox").update();
        expireLease(jdbc);
        var restarted = new OrderEventRelay(outbox, kafka, transactions, metrics);
        assertThat(restarted.publishNext()).isTrue();
        assertThat(restarted.publishNext()).isTrue();
        assertThat(restarted.publishNext()).isFalse();
        long drainedAt = System.nanoTime();
        assertThat(count(jdbc, "order_event_outbox WHERE published_at IS NULL")).isZero();
        assertThat(metrics.scrape())
                .contains("events_outbox_oldest_pending_seconds 0.0\n")
                .contains("events_outbox_publish_failures_total 2.0\n");
        System.out.printf(Locale.ROOT,
                "Outbox drill: lag during outage %.3f s; pending 2 → 0; failures 1 → 2; "
                        + "broker stopped to drain %d ms; broker ready to drain %d ms (test expires leases)%n",
                outageLag, TimeUnit.NANOSECONDS.toMillis(drainedAt - stoppedAt),
                TimeUnit.NANOSECONDS.toMillis(drainedAt - brokerReadyAt));
        kafka.send(TOPIC, "201", "{\"pin\":\"private\"}").get(10, TimeUnit.SECONDS);

        List<ConsumerRecord<String, String>> records = broker.readRecords();
        assertThat(records).hasSize(4).extracting(ConsumerRecord::partition).containsOnly(records.getFirst().partition());
        assertThat(records).extracting(ConsumerRecord::key).containsOnly("201");
        assertThat(records.subList(0, 3)).extracting(record -> json.read(record.value()).eventId())
                .containsExactly(first.eventId(), first.eventId(), second.eventId());

        Consumer<OrderEvent> effect = event -> jdbc.sql("INSERT INTO projection_stub VALUES (:sequence)")
                .param("sequence", event.eventSequence()).update();
        assertThatThrownBy(() -> inbox.receive(CONSUMER, records.get(2), effect)).hasMessageContaining("sequence gap");
        assertThatThrownBy(() -> inbox.receive(CONSUMER, records.getFirst(), event -> {
            effect.accept(event);
            throw new IllegalStateException("Effect failed");
        })).hasMessage("Effect failed");
        assertThat(count(jdbc, "projection_stub")).isZero();
        assertThat(count(jdbc, "order_event_inbox")).isZero();

        assertThat(inbox.receive(CONSUMER, records.getFirst(), effect)).isEqualTo(APPLIED);
        assertThat(inbox.receive(CONSUMER, records.get(1), effect)).isEqualTo(DUPLICATE);
        assertThat(inbox.receive(CONSUMER, records.get(2), effect)).isEqualTo(APPLIED);
        assertThat(inbox.receive(CONSUMER, records.getLast(), effect)).isEqualTo(QUARANTINED);
        assertThat(inbox.receive(CONSUMER, records.getLast(), effect)).isEqualTo(QUARANTINED);
        assertThat(count(jdbc, "order_event_quarantine WHERE reason = 'INVALID_ENVELOPE'")).isOne();

        String actor = "109";
        UUID replayId = inbox.replay(first.eventId(), CONSUMER, actor, effect);
        assertThat(jdbc.sql("SELECT applied FROM order_event_replay WHERE replay_id = :id AND requested_by = :actor")
                .param("id", replayId).param("actor", actor).query(Boolean.class).single()).isFalse();
        assertThat(jdbc.sql("SELECT event_sequence FROM projection_stub ORDER BY event_sequence")
                .query(Long.class).list()).containsExactly(1L, 2L);

        String rebuilding = "test-rebuild";
        assertThatThrownBy(() -> inbox.receive(rebuilding, records.get(2), event -> {}))
                .hasMessageContaining("sequence gap");
        UUID recoveryId = inbox.replay(first.eventId(), rebuilding, actor, event -> {});
        assertThat(jdbc.sql("SELECT applied FROM order_event_replay WHERE replay_id = :id")
                .param("id", recoveryId).query(Boolean.class).single()).isTrue();
        assertThat(inbox.receive(rebuilding, records.get(2), event -> {})).isEqualTo(APPLIED);
    }

    private static long count(JdbcClient jdbc, String table) {
        return jdbc.sql("SELECT count(*) FROM " + table).query(Long.class).single();
    }

    private void expireLease(JdbcClient jdbc) {
        jdbc.sql("UPDATE order_event_outbox SET available_at = clock_timestamp() WHERE lease_token IS NOT NULL").update();
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    static class Transactions {}

    private static final class LocalKafka implements AutoCloseable {
        private final Path tmp;
        private final Path bin;
        private final Path config;
        private final Map<String, Object> common;
        private Process process;

        LocalKafka(Path tmp) throws Exception {
            this.tmp = tmp;
            bin = Path.of(System.getenv("EVT01_KAFKA_HOME"), "bin");
            config = tmp.resolve("server.properties");
            int port = freePort();
            int controller = freePort();
            common = Map.of("bootstrap.servers", "127.0.0.1:" + port, "request.timeout.ms", 3_000);
            Files.writeString(config, """
                    process.roles=broker,controller
                    node.id=1
                    controller.quorum.voters=1@127.0.0.1:%d
                    listeners=PLAINTEXT://127.0.0.1:%d,CONTROLLER://127.0.0.1:%d
                    advertised.listeners=PLAINTEXT://127.0.0.1:%d
                    controller.listener.names=CONTROLLER
                    offsets.topic.replication.factor=1
                    auto.create.topics.enable=false
                    log.dirs=%s
                    """.formatted(controller, port, controller, port, tmp.resolve("storage")));
            var format = command("kafka-storage.sh", "format", "-t", Uuid.randomUuid().toString(), "-c", config.toString());
            if (!format.waitFor(30, TimeUnit.SECONDS) || format.exitValue() != 0) {
                format.destroyForcibly();
                throw new IOException("Kafka storage format failed: " + Files.readString(tmp.resolve("broker.log")));
            }
        }

        void start() throws Exception {
            process = command("kafka-server-start.sh", config.toString());
            try (Admin admin = Admin.create(common)) {
                assertThat(admin.describeCluster().nodes().get(30, TimeUnit.SECONDS)).isNotEmpty();
            }
        }

        void createTopic() throws Exception {
            try (Admin admin = Admin.create(common)) {
                admin.createTopics(List.of(new NewTopic(TOPIC, 3, (short) 1))).all().get(30, TimeUnit.SECONDS);
            }
        }

        void stop() throws InterruptedException {
            if (process != null) {
                process.destroy();
                if (!process.waitFor(15, TimeUnit.SECONDS)) {
                    process.destroyForcibly().waitFor();
                }
                process = null;
            }
        }

        DefaultKafkaProducerFactory<String, String> producerFactory() {
            var producerConfig = new HashMap<>(common);
            producerConfig.putAll(Map.of("key.serializer", "org.apache.kafka.common.serialization.StringSerializer",
                    "value.serializer", "org.apache.kafka.common.serialization.StringSerializer", "acks", "all",
                    "enable.idempotence", true, "max.block.ms", 5_000, "delivery.timeout.ms", 10_000));
            return new DefaultKafkaProducerFactory<>(producerConfig);
        }

        List<ConsumerRecord<String, String>> readRecords() {
            try (var consumer = new KafkaConsumer<>(common, new StringDeserializer(), new StringDeserializer())) {
                var partitions = consumer.partitionsFor(TOPIC).stream()
                        .map(partition -> new TopicPartition(TOPIC, partition.partition())).toList();
                consumer.assign(partitions);
                consumer.seekToBeginning(partitions);
                var records = new ArrayList<ConsumerRecord<String, String>>();
                Instant stopAt = Instant.now().plusSeconds(15);
                while (records.size() < 4 && Instant.now().isBefore(stopAt)) {
                    consumer.poll(Duration.ofMillis(200)).forEach(records::add);
                }
                return records;
            }
        }

        private Process command(String script, String... args) throws IOException {
            var command = new ArrayList<>(List.of(bin.resolve(script).toString()));
            command.addAll(List.of(args));
            var child = new ProcessBuilder(command)
                    .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.appendTo(tmp.resolve("broker.log").toFile()));
            child.environment().put("KAFKA_HEAP_OPTS", "-Xms128m -Xmx256m");
            return child.start();
        }

        private static int freePort() throws IOException {
            try (var socket = new ServerSocket(0)) {
                return socket.getLocalPort();
            }
        }

        @Override
        public void close() throws InterruptedException {
            stop();
        }
    }
}
