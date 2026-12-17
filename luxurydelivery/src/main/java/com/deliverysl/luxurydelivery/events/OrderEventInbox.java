package com.deliverysl.luxurydelivery.events;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;
import java.util.function.Consumer;

public class OrderEventInbox {
    public enum Result { APPLIED, DUPLICATE, QUARANTINED }

    private final JdbcClient jdbc;
    private final OrderEventJson json;

    public OrderEventInbox(JdbcClient jdbc, OrderEventJson json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Transactional
    public Result receive(String consumer, ConsumerRecord<String, String> record, Consumer<OrderEvent> effect) {
        OrderEvent event;
        try {
            event = json.read(record.value());
        } catch (IllegalArgumentException e) {
            return quarantine(consumer, record, "INVALID_ENVELOPE");
        }
        if (!OrderEvent.TOPIC.equals(record.topic()) || !event.aggregateId().equals(record.key())) {
            return quarantine(consumer, record, "UNEXPECTED_TOPIC_OR_KEY");
        }
        Result result = apply(consumer, event, effect);
        return result == Result.QUARANTINED ? quarantine(consumer, record, "CONFLICTING_IDENTITY") : result;
    }

    @Transactional
    public UUID replay(UUID eventId, String consumer, String requestedBy, Consumer<OrderEvent> localEffect) {
        if (requestedBy == null || !requestedBy.matches("[1-9][0-9]{0,18}")) {
            throw new IllegalArgumentException("Replay requires the operator's userId");
        }
        String envelope = jdbc.sql("""
                SELECT envelope::text FROM order_event_outbox
                WHERE event_id = :eventId AND published_at IS NOT NULL
                """).param("eventId", eventId).query(String.class).optional()
                .orElseThrow(() -> new IllegalArgumentException("Published order event not found"));
        Result result = apply(consumer, json.read(envelope), localEffect);
        if (result == Result.QUARANTINED) {
            throw new IllegalStateException("Conflicting order event identity in replay");
        }
        UUID replayId = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO order_event_replay (replay_id, event_id, consumer, requested_by, applied)
                VALUES (:replayId, :eventId, :consumer, :requestedBy, :applied)
                """).param("replayId", replayId).param("eventId", eventId).param("consumer", consumer)
                .param("requestedBy", requestedBy)
                .param("applied", result == Result.APPLIED).update();
        return replayId;
    }

    private Result apply(String consumer, OrderEvent event, Consumer<OrderEvent> effect) {
        if (event.eventSequence() > 1 && !jdbc.sql("""
                SELECT EXISTS (
                    SELECT 1 FROM order_event_inbox
                    WHERE consumer = :consumer AND aggregate_id = :aggregateId AND event_sequence = :previous
                )
                """).param("consumer", consumer).param("aggregateId", event.aggregateId())
                .param("previous", event.eventSequence() - 1).query(Boolean.class).single()) {
            throw new IllegalStateException("Order event sequence gap: aggregate " + event.aggregateId()
                    + ", sequence " + event.eventSequence());
        }

        int inserted = jdbc.sql("""
                INSERT INTO order_event_inbox (consumer, event_id, aggregate_id, event_sequence)
                VALUES (:consumer, :eventId, :aggregateId, :sequence)
                ON CONFLICT DO NOTHING
                """).param("consumer", consumer).param("eventId", event.eventId())
                .param("aggregateId", event.aggregateId()).param("sequence", event.eventSequence()).update();

        if (inserted == 1) {
            effect.accept(event);
            return Result.APPLIED;
        }

        boolean sameIdentity = jdbc.sql("""
                SELECT EXISTS (
                    SELECT 1 FROM order_event_inbox
                    WHERE consumer = :consumer AND event_id = :eventId
                      AND aggregate_id = :aggregateId AND event_sequence = :sequence
                )
                """).param("consumer", consumer).param("eventId", event.eventId())
                .param("aggregateId", event.aggregateId()).param("sequence", event.eventSequence())
                .query(Boolean.class).single();
        return sameIdentity ? Result.DUPLICATE : Result.QUARANTINED;
    }

    private Result quarantine(String consumer, ConsumerRecord<String, String> record, String reason) {
        jdbc.sql("""
                INSERT INTO order_event_quarantine (consumer, topic, partition_id, record_offset, reason)
                VALUES (:consumer, :topic, :partition, :offset, :reason)
                ON CONFLICT DO NOTHING
                """).param("consumer", consumer).param("topic", record.topic()).param("partition", record.partition())
                .param("offset", record.offset()).param("reason", reason).update();
        return Result.QUARANTINED;
    }
}
