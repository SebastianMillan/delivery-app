package com.deliverysl.luxurydelivery.tracking.repository;

import com.deliverysl.luxurydelivery.tracking.dto.AssignmentLocation.Sample;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

@Repository
@Profile("postgres")
@RequiredArgsConstructor
public class AssignmentLocationRepository {
    private final JdbcClient jdbc;

    public Optional<Instant> pickedUpAt(long orderId) {
        return jdbc.sql("""
                SELECT occurred_at FROM order_event WHERE order_id = :orderId AND action = 'PICK_UP'
                ORDER BY id DESC LIMIT 1
                """).param("orderId", orderId).query(OffsetDateTime.class).optional().map(OffsetDateTime::toInstant);
    }

    public Optional<Latest> find(UUID assignmentId) {
        return jdbc.sql("""
                SELECT sequence, sampled_at, received_at, latitude, longitude, accuracy_meters
                FROM assignment_location WHERE assignment_id = :id
                """).param("id", assignmentId).query((row, index) -> {
            var sampledAt = row.getObject("sampled_at", OffsetDateTime.class).toInstant();
            var receivedAt = row.getObject("received_at", OffsetDateTime.class).toInstant();
            long sequence = row.getLong("sequence");
            Double latitude = row.getObject("latitude", Double.class);
            Sample position = latitude == null ? null : new Sample(latitude, row.getDouble("longitude"),
                    row.getDouble("accuracy_meters"), sequence, sampledAt);
            return new Latest(sequence, sampledAt, receivedAt, position);
        }).optional();
    }

    public void save(UUID assignmentId, Sample sample, Instant now) {
        jdbc.sql("""
                INSERT INTO assignment_location (assignment_id, sequence, sampled_at, received_at,
                    latitude, longitude, accuracy_meters)
                VALUES (:id, :sequence, :sampledAt, :receivedAt, :latitude, :longitude, :accuracy)
                ON CONFLICT (assignment_id) DO UPDATE SET sequence = excluded.sequence,
                    sampled_at = excluded.sampled_at, received_at = excluded.received_at,
                    latitude = excluded.latitude, longitude = excluded.longitude, accuracy_meters = excluded.accuracy_meters
                """).param("id", assignmentId).param("sequence", sample.sequence())
                .param("sampledAt", sample.sampledAt().atOffset(ZoneOffset.UTC)).param("receivedAt", now.atOffset(ZoneOffset.UTC))
                .param("latitude", sample.latitude()).param("longitude", sample.longitude()).param("accuracy", sample.accuracyMeters())
                .update();
    }

    public void forgetPositionsThrough(Instant cutoff) {
        // Keep the high-water mark until release, even after clearing the position.
        jdbc.sql("""
                UPDATE assignment_location SET latitude = NULL, longitude = NULL, accuracy_meters = NULL
                WHERE sampled_at <= :cutoff AND latitude IS NOT NULL
                """).param("cutoff", cutoff.atOffset(ZoneOffset.UTC)).update();
    }

    public record Latest(long sequence, Instant sampledAt, Instant receivedAt, Sample position) {}
}
