package com.deliverysl.luxurydelivery.dispatch.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
@Profile("postgres & dispatch & delivery-proof")
@RequiredArgsConstructor
public class DeliveryProofRepository {
    private static final int MAX_ATTEMPTS = 3;

    private final JdbcClient jdbc;

    public Optional<Proof> find(UUID assignmentId) {
        return jdbc.sql("SELECT * FROM dispatch_delivery_proof WHERE assignment_id = :assignment")
                .param("assignment", assignmentId).query((row, i) -> new Proof(
                        row.getObject("pickup_request_id", UUID.class),
                        row.getObject("expires_at", OffsetDateTime.class).toInstant(),
                        List.of((UUID[]) row.getArray("failed_request_ids").getArray()),
                        row.getObject("delivery_request_id", UUID.class))).optional();
    }

    // All changes are serialized by the order lock.
    public void start(UUID assignmentId, UUID requestId, Instant expiresAt) {
        jdbc.sql("""
                INSERT INTO dispatch_delivery_proof (assignment_id, pickup_request_id, expires_at)
                VALUES (:assignment, :request, :expires)
                """).param("assignment", assignmentId).param("request", requestId)
                .param("expires", expiresAt.atOffset(ZoneOffset.UTC)).update();
    }

    public void fail(UUID assignmentId, UUID requestId) {
        jdbc.sql("""
                UPDATE dispatch_delivery_proof SET failed_request_ids = array_append(failed_request_ids, :request)
                WHERE assignment_id = :assignment
                """).param("assignment", assignmentId).param("request", requestId).update();
    }

    public void consume(UUID assignmentId, UUID requestId, Instant now) {
        jdbc.sql("""
                UPDATE dispatch_delivery_proof SET delivery_request_id = :request, consumed_at = :now
                WHERE assignment_id = :assignment
                """).param("assignment", assignmentId).param("request", requestId)
                .param("now", now.atOffset(ZoneOffset.UTC)).update();
    }

    public record Proof(UUID pickupRequestId, Instant expiresAt, List<UUID> failedRequests, UUID deliveryRequestId) {
        public int version() {
            return deliveryRequestId == null ? 1 : 2;
        }

        public boolean exhausted() {
            return failedRequests.size() >= MAX_ATTEMPTS;
        }
    }
}
