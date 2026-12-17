package com.deliverysl.luxurydelivery.coverage.repository;

import com.deliverysl.luxurydelivery.coverage.dto.DeliveryPolicyManagement.Closure;
import com.deliverysl.luxurydelivery.coverage.dto.DeliveryPolicyManagement.Opening;
import com.deliverysl.luxurydelivery.coverage.dto.DeliveryPolicyManagement.Policy;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.DayOfWeek;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.util.Optional;

@Repository
@Profile("postgres")
@RequiredArgsConstructor
public class DeliveryPolicyManagementRepository {
    private final JdbcClient jdbc;

    public boolean lockActiveRestaurant(long restaurantId) {
        return jdbc.sql("SELECT id FROM delivery.restaurant WHERE id = :id AND active FOR UPDATE")
                .param("id", restaurantId).query(Long.class).optional().isPresent();
    }

    public Optional<Policy> find(long restaurantId) {
        var settings = jdbc.sql("SELECT time_zone, paused FROM delivery.delivery_policy WHERE restaurant_id = :id")
                .param("id", restaurantId)
                .query((row, index) -> new Settings(row.getString("time_zone"), row.getBoolean("paused")))
                .optional();
        return settings.map(value -> new Policy(value.timeZone(), value.paused(),
                jdbc.sql("""
                        SELECT iso_day, opens_at, closes_at FROM delivery.delivery_opening
                        WHERE restaurant_id = :id ORDER BY iso_day, opens_at, closes_at
                        """).param("id", restaurantId).query((row, index) -> new Opening(
                        DayOfWeek.of(row.getInt("iso_day")).name(),
                        row.getObject("opens_at", LocalTime.class).toString(),
                        row.getObject("closes_at", LocalTime.class).toString())).list(),
                jdbc.sql("""
                        SELECT starts_at, ends_at FROM delivery.delivery_closure
                        WHERE restaurant_id = :id ORDER BY starts_at
                        """).param("id", restaurantId).query((row, index) -> new Closure(
                        row.getObject("starts_at", OffsetDateTime.class).toInstant().toString(),
                        row.getObject("ends_at", OffsetDateTime.class).toInstant().toString())).list()));
    }

    public void replace(long restaurantId, Policy policy) {
        jdbc.sql("""
                INSERT INTO delivery.delivery_policy (restaurant_id, time_zone, paused)
                VALUES (:id, :timeZone, :paused)
                ON CONFLICT (restaurant_id) DO UPDATE SET time_zone = EXCLUDED.time_zone, paused = EXCLUDED.paused
                """).param("id", restaurantId).param("timeZone", policy.timeZone()).param("paused", policy.paused())
                .update();
        jdbc.sql("DELETE FROM delivery.delivery_opening WHERE restaurant_id = :id").param("id", restaurantId).update();
        for (Opening opening : policy.openings()) {
            jdbc.sql("""
                    INSERT INTO delivery.delivery_opening (restaurant_id, iso_day, opens_at, closes_at)
                    VALUES (:id, :day, :opensAt, :closesAt)
                    """).param("id", restaurantId).param("day", DayOfWeek.valueOf(opening.day()).getValue())
                    .param("opensAt", LocalTime.parse(opening.opensAt())).param("closesAt", LocalTime.parse(opening.closesAt()))
                    .update();
        }
        jdbc.sql("DELETE FROM delivery.delivery_closure WHERE restaurant_id = :id").param("id", restaurantId).update();
        for (Closure closure : policy.closures()) {
            jdbc.sql("""
                    INSERT INTO delivery.delivery_closure (restaurant_id, starts_at, ends_at)
                    VALUES (:id, :startsAt, :endsAt)
                    """).param("id", restaurantId).param("startsAt", OffsetDateTime.parse(closure.startsAt()))
                    .param("endsAt", OffsetDateTime.parse(closure.endsAt())).update();
        }
    }

    private record Settings(String timeZone, boolean paused) {}
}
