package com.deliverysl.luxurydelivery.events;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.ObjectWriter;
import tools.jackson.databind.cfg.DateTimeFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.UUID;

public final class OrderEventJson {
    private final ObjectReader reader;
    private final ObjectWriter writer;

    public OrderEventJson(JsonMapper mapper) {
        reader = mapper.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY, DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
        writer = mapper.writerFor(OrderEvent.class).without(DateTimeFeature.WRITE_DATES_AS_TIMESTAMPS);
    }

    public String write(OrderEvent event) {
        try {
            return writer.writeValueAsString(event);
        } catch (JacksonException e) {
            throw new IllegalArgumentException("Cannot serialize order event", e);
        }
    }

    public OrderEvent read(String value) {
        try {
            if (value != null && reader.readTree(value) instanceof ObjectNode envelope && envelope.size() == 9
                    && envelope.path("payload") instanceof ObjectNode payload) {
                return new OrderEvent(uuid(envelope.path("eventId")), envelope.path("eventType").stringValue(null),
                        Math.toIntExact(integer(envelope.path("schemaVersion"))),
                        envelope.path("aggregateId").stringValue(null), integer(envelope.path("aggregateVersion")),
                        integer(envelope.path("eventSequence")), instant(envelope.path("occurredAt")),
                        uuid(envelope.path("correlationId")), payload);
            }
        } catch (JacksonException | DateTimeParseException | ArithmeticException e) {
            // Kafka values can contain personal data; do not retain or log parser errors.
        }
        throw new IllegalArgumentException("Invalid order event envelope");
    }

    private static UUID uuid(JsonNode value) {
        return OrderEvent.hasUuid(value) ? UUID.fromString(value.stringValue()) : null;
    }

    private static Instant instant(JsonNode value) {
        return value.isString() ? Instant.parse(value.stringValue()) : null;
    }

    private static long integer(JsonNode value) {
        if (!value.isNumber()) {
            throw new IllegalArgumentException("Invalid order event envelope");
        }
        return value.decimalValue().longValueExact();
    }
}
