package com.deliverysl.luxurydelivery.coverage.repository;

import com.deliverysl.luxurydelivery.coverage.model.DeliveryTariff;
import com.deliverysl.luxurydelivery.coverage.model.WeeklyOpening;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

@Repository
@Profile("postgres")
@RequiredArgsConstructor
public class CoverageRepository {

    private final JdbcClient jdbc;

    public record Policy(ZoneId timeZone, boolean paused, boolean closedExceptionally,
                         List<WeeklyOpening> openings, Optional<DeliveryTariff> tariff) {}

    public Optional<Policy> findPolicy(long restaurantId, double longitude, double latitude, Instant now) {
        // Read the policy, winning zone and schedule in one database snapshot.
        return jdbc.sql("""
                SELECT p.time_zone, p.paused, EXISTS (
                    SELECT 1 FROM delivery.delivery_closure c
                    WHERE c.restaurant_id = p.restaurant_id AND c.starts_at <= :now AND :now < c.ends_at
                ) AS closed, o.iso_day, o.opens_at, o.closes_at, z.fee, z.minimum_subtotal, z.lead_minutes
                FROM delivery.delivery_policy p
                JOIN delivery.restaurant r ON r.id = p.restaurant_id AND r.active
                LEFT JOIN delivery.delivery_opening o ON o.restaurant_id = p.restaurant_id
                LEFT JOIN LATERAL (
                    SELECT fee, minimum_subtotal, lead_minutes
                    FROM delivery.delivery_zone
                    WHERE restaurant_id = p.restaurant_id
                      AND public.ST_Covers(area, public.ST_SetSRID(public.ST_MakePoint(:longitude, :latitude), 4326))
                    ORDER BY priority DESC, id ASC
                    LIMIT 1
                ) z ON true
                WHERE p.restaurant_id = :restaurantId
                """)
                .param("restaurantId", restaurantId)
                .param("longitude", longitude)
                .param("latitude", latitude)
                .param("now", now.atOffset(ZoneOffset.UTC))
                .query(rows -> {
                    if (!rows.next()) {
                        return Optional.empty();
                    }
                    var zone = ZoneId.of(rows.getString("time_zone"));
                    boolean paused = rows.getBoolean("paused");
                    boolean closed = rows.getBoolean("closed");
                    var fee = rows.getBigDecimal("fee");
                    var tariff = fee == null ? Optional.<DeliveryTariff>empty()
                            : Optional.of(new DeliveryTariff(fee, rows.getBigDecimal("minimum_subtotal"),
                                    rows.getInt("lead_minutes")));
                    var openings = new ArrayList<WeeklyOpening>();
                    do {
                        int day = rows.getInt("iso_day");
                        if (!rows.wasNull()) {
                            openings.add(new WeeklyOpening(DayOfWeek.of(day), rows.getObject("opens_at", LocalTime.class),
                                    rows.getObject("closes_at", LocalTime.class)));
                        }
                    } while (rows.next());
                    return Optional.of(new Policy(zone, paused, closed, List.copyOf(openings), tariff));
                });
    }
}
