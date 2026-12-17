package com.deliverysl.luxurydelivery.events;

import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.Uuid;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;

import java.io.IOException;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static com.deliverysl.luxurydelivery.events.OrderEvent.TOPIC;
import static org.assertj.core.api.Assertions.assertThat;

public final class LocalKafka implements AutoCloseable {
    private final Path tmp;
    private final Path bin;
    private final Path config;
    private final Map<String, Object> common;
    private Process process;

    public LocalKafka(Path tmp) throws Exception {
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

    public void start() throws Exception {
        process = command("kafka-server-start.sh", config.toString());
        try (Admin admin = Admin.create(common)) {
            assertThat(admin.describeCluster().nodes().get(30, TimeUnit.SECONDS)).isNotEmpty();
        }
    }

    public void createTopic() throws Exception {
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

    public DefaultKafkaProducerFactory<String, String> producerFactory() {
        var producerConfig = new HashMap<>(common);
        producerConfig.putAll(Map.of("key.serializer", "org.apache.kafka.common.serialization.StringSerializer",
                "value.serializer", "org.apache.kafka.common.serialization.StringSerializer", "acks", "all",
                "enable.idempotence", true, "max.block.ms", 5_000, "delivery.timeout.ms", 10_000));
        return new DefaultKafkaProducerFactory<>(producerConfig);
    }

    public List<ConsumerRecord<String, String>> readRecords(int expected) {
        try (var consumer = new KafkaConsumer<>(common, new StringDeserializer(), new StringDeserializer())) {
            var partitions = consumer.partitionsFor(TOPIC).stream()
                    .map(partition -> new TopicPartition(TOPIC, partition.partition())).toList();
            consumer.assign(partitions);
            consumer.seekToBeginning(partitions);
            var records = new ArrayList<ConsumerRecord<String, String>>();
            Instant stopAt = Instant.now().plusSeconds(15);
            while (records.size() < expected && Instant.now().isBefore(stopAt)) {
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
