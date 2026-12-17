package com.deliverysl.luxurydelivery.events;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

public record OrderEvent(
        UUID eventId,
        String eventType,
        int schemaVersion,
        String aggregateId,
        long aggregateVersion,
        long eventSequence,
        Instant occurredAt,
        UUID correlationId,
        ObjectNode payload
) {
    public static final String TOPIC = "orders.events.v1";
    private static final long MAX_SAFE_INTEGER = 9_007_199_254_740_991L;
    private static final Pattern ORDER_ID = Pattern.compile("[1-9][0-9]{0,18}");
    private static final Pattern UUID_TEXT = Pattern.compile(
            "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}", Pattern.CASE_INSENSITIVE);
    private static final Set<String> ORDER_STATES =
            Set.of("IN_KITCHEN", "READY", "ON_DELIVERY", "DELIVERED", "CANCELLED", "NOT_DELIVERED");

    public OrderEvent {
        if (eventId == null || eventType == null
                || schemaVersion != 1 || aggregateId == null || !ORDER_ID.matcher(aggregateId).matches()
                || aggregateVersion < 0 || aggregateVersion > MAX_SAFE_INTEGER
                || eventSequence < 1 || eventSequence > MAX_SAFE_INTEGER
                || occurredAt == null || correlationId == null || !acceptsPayload(eventType, payload)) {
            throw new IllegalArgumentException("Invalid order event envelope");
        }
        payload = payload.deepCopy();
    }

    @Override
    public ObjectNode payload() {
        return payload.deepCopy();
    }

    static boolean hasUuid(JsonNode value) {
        return value.isString() && UUID_TEXT.matcher(value.stringValue()).matches();
    }

    private static boolean acceptsPayload(String eventType, ObjectNode payload) {
        if (payload == null || payload.size() != 1) {
            return false;
        }
        return switch (eventType) {
            case "order.created" -> payload.path("state").stringValue("").equals("PENDING");
            case "order.state-changed" -> ORDER_STATES.contains(payload.path("state").stringValue(""));
            case "dispatch.assignment-accepted" -> hasUuid(payload.path("assignmentId"));
            case "message.created" -> hasUuid(payload.path("messageId"));
            default -> false;
        };
    }
}
