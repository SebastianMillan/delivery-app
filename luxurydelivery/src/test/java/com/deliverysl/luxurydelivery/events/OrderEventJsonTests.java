package com.deliverysl.luxurydelivery.events;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class OrderEventJsonTests {
    private final JsonMapper mapper = new JsonMapper();
    private final OrderEventJson json = new OrderEventJson(mapper);

    @Test
    void emitsOnlyTheVersionedEnvelopeAndKeepsThePayloadImmutable() throws Exception {
        ObjectNode payload = mapper.createObjectNode().put("state", "PENDING");
        OrderEvent event = new OrderEvent(UUID.randomUUID(), "order.created", 1, "201", 0, 1,
                Instant.parse("2030-01-15T12:03:00Z"), UUID.randomUUID(), payload);
        payload.put("address", "private");
        event.payload().put("address", "private");
        String encoded = json.write(event);

        assertThat(json.read(encoded)).isEqualTo(event);
        assertThat(json.read(encoded.replace("2030-01-15T12:03:00Z", "2030-01-15T13:03:00+01:00")
                .replace("\"eventSequence\":1", "\"eventSequence\":1.0"))).isEqualTo(event);
        assertThat(mapper.readTree(encoded)).hasSize(9);
        assertThat(mapper.readTree(encoded).path("occurredAt").stringValue()).isEqualTo("2030-01-15T12:03:00Z");
        assertThat(encoded).doesNotContain("private");
    }

    @Test
    void rejectsUnsupportedOrMalformedRecordsWithoutExposingTheirValues() {
        OrderEvent event = new OrderEvent(UUID.randomUUID(), "order.created", 1, "201", 0, 1,
                Instant.EPOCH, UUID.randomUUID(), mapper.createObjectNode().put("state", "PENDING"));
        String encoded = json.write(event);

        for (String invalid : new String[] {
                encoded.replace("\"PENDING\"", "\"PENDING\",\"pin\":\"private\""),
                encoded.replace("\"PENDING\"", "\"READY\""),
                encoded.replace("\"PENDING\"", "{\"state\":\"PENDING\"}"),
                encoded.replace("\"order.created\"", "\"order.unknown\""),
                encoded.replace("\"schemaVersion\":1", "\"schemaVersion\":2"),
                encoded.replace("\"eventSequence\":1", "\"eventSequence\":1.5"),
                encoded.replace("\"eventSequence\":1", "\"eventSequence\":9007199254740992"),
                encoded.replace("\"aggregateVersion\":0,", ""),
                encoded.replace("\"201\"", "201"),
                encoded.replace("\"201\"", "\"001\""),
                encoded.replace("\"1970-01-01T00:00:00Z\"", "0"),
                encoded.replace("\"1970-01-01T00:00:00Z\"", "\"0\""),
                encoded.replace("\"201\"", "\"201\",\"aggregateId\":\"202\""),
                encoded + "{}"
        }) {
            assertThatIllegalArgumentException().isThrownBy(() -> json.read(invalid))
                    .withMessage("Invalid order event envelope").withNoCause();
        }
    }

    @Test
    void roundTripsBase03FixturesWithoutChangingTheirKeysOrValues() throws Exception {
        String override = System.getProperty("evt01.contract.fixtures");
        Path fixtures = Path.of(override == null ? "../contracts/fixtures/events.json" : override);
        assumeTrue(override != null || Files.isRegularFile(fixtures), "BASE-03 is not present in this worktree");
        JsonNode records = mapper.readTree(fixtures.toFile());
        assertThat(records).isNotEmpty();
        for (JsonNode record : records) {
            OrderEvent event = json.read(record.path("value").toString());
            assertThat(event.aggregateId()).isEqualTo(record.path("key").stringValue());
            assertThat(mapper.readTree(json.write(event))).isEqualTo(record.path("value"));
        }
    }
}
