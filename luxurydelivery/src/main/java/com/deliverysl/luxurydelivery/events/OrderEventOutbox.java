package com.deliverysl.luxurydelivery.events;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;
import java.util.UUID;

public class OrderEventOutbox {
    private final JdbcClient jdbc;
    private final OrderEventJson json;

    public OrderEventOutbox(JdbcClient jdbc, OrderEventJson json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    // Like append, this requires the producer to hold the aggregate's write lock.
    @Transactional(propagation = Propagation.MANDATORY)
    public long nextSequence(String aggregateId) {
        return jdbc.sql("""
                SELECT COALESCE(MAX(event_sequence), 0) + 1
                FROM order_event_outbox WHERE aggregate_id = :aggregateId
                """).param("aggregateId", aggregateId).query(Long.class).single();
    }

    // The producer serializes writes for the order and allocates its sequence in this transaction.
    @Transactional(propagation = Propagation.MANDATORY)
    public void append(OrderEvent event) {
        int written = jdbc.sql("""
                INSERT INTO order_event_outbox (event_id, aggregate_id, event_sequence, envelope)
                SELECT :eventId, :aggregateId, :sequence, CAST(:envelope AS jsonb)
                WHERE :sequence = 1 OR EXISTS (
                    SELECT 1 FROM order_event_outbox
                    WHERE aggregate_id = :aggregateId AND event_sequence = :sequence - 1
                )
                """)
                .param("eventId", event.eventId())
                .param("aggregateId", event.aggregateId())
                .param("sequence", event.eventSequence())
                .param("envelope", json.write(event))
                .update();
        if (written != 1) {
            throw new IllegalStateException("Previous order event is missing from outbox");
        }
    }

    Optional<UUID> claim(UUID token) {
        return jdbc.sql("""
                WITH candidate AS (
                    SELECT pending.event_id FROM order_event_outbox pending
                    WHERE pending.published_at IS NULL AND pending.available_at <= statement_timestamp()
                      AND NOT EXISTS (
                          SELECT 1 FROM order_event_outbox predecessor
                          WHERE predecessor.aggregate_id = pending.aggregate_id
                            AND predecessor.event_sequence < pending.event_sequence
                            AND predecessor.published_at IS NULL
                      )
                    ORDER BY pending.available_at, pending.event_id
                    LIMIT 1 FOR UPDATE OF pending SKIP LOCKED
                )
                UPDATE order_event_outbox pending
                SET lease_token = :token, available_at = clock_timestamp() + interval '30 seconds'
                FROM candidate WHERE pending.event_id = candidate.event_id
                RETURNING pending.event_id
                """).param("token", token).query(UUID.class).optional();
    }

    Optional<Publication> lockClaim(UUID id, UUID token) {
        return jdbc.sql("""
                SELECT aggregate_id, envelope::text FROM order_event_outbox
                WHERE event_id = :id AND lease_token = :token
                  AND published_at IS NULL AND available_at > clock_timestamp()
                FOR UPDATE
                """).param("id", id).param("token", token)
                .query((row, index) -> new Publication(row.getString(1), row.getString(2)))
                .optional();
    }

    void markPublished(UUID id) {
        jdbc.sql("""
                UPDATE order_event_outbox SET published_at = clock_timestamp(), lease_token = NULL
                WHERE event_id = :id
                """).param("id", id).update();
    }

    record Publication(String key, String envelope) {}
}
