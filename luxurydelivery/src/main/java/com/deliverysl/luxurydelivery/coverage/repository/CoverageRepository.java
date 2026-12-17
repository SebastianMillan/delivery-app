package com.deliverysl.luxurydelivery.coverage.repository;

import com.deliverysl.luxurydelivery.coverage.model.DeliveryTariff;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.SqlArrayValue;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.time.zone.ZoneRules;
import java.util.Arrays;
import java.util.Optional;

@Repository
@Profile("postgres")
@RequiredArgsConstructor
public class CoverageRepository {

    private static final String[] ZONE_IDS = ZoneId.getAvailableZoneIds().toArray(String[]::new);
    private static final ZoneRules[] ZONE_RULES = Arrays.stream(ZONE_IDS)
            .map(id -> ZoneId.of(id).getRules()).toArray(ZoneRules[]::new);

    // Both readers use this projection from a restaurant aliased r before any pagination.
    public static final String POLICY_AT_DESTINATION = """
            JOIN delivery.delivery_policy p ON p.restaurant_id = r.id
            JOIN unnest(CAST(:zoneIds AS text[]), CAST(:offsetSeconds AS integer[])) tz(zone_id, seconds)
                ON tz.zone_id = p.time_zone
            CROSS JOIN LATERAL (
                SELECT (CAST(:now AS timestamptz) AT TIME ZONE 'UTC') + tz.seconds * INTERVAL '1 second' AS local_at
            ) site
            CROSS JOIN LATERAL (
                SELECT EXTRACT(ISODOW FROM site.local_at) AS iso_day, CAST(site.local_at AS time) AS wall_time
            ) clock
            CROSS JOIN LATERAL (
                SELECT NOT EXISTS (
                    SELECT 1 FROM delivery.delivery_closure c
                    WHERE c.restaurant_id = r.id AND c.starts_at <= :now AND :now < c.ends_at
                ) AND EXISTS (
                    SELECT 1 FROM delivery.delivery_opening o
                    WHERE o.restaurant_id = r.id AND CASE
                        WHEN o.opens_at = o.closes_at THEN o.iso_day = clock.iso_day
                        WHEN o.opens_at < o.closes_at THEN
                            o.iso_day = clock.iso_day AND clock.wall_time >= o.opens_at AND clock.wall_time < o.closes_at
                        ELSE (o.iso_day = clock.iso_day AND clock.wall_time >= o.opens_at)
                            OR (o.iso_day % 7 + 1 = clock.iso_day AND clock.wall_time < o.closes_at)
                    END
                ) AS is_open
            ) schedule
            LEFT JOIN LATERAL (
                SELECT fee, minimum_subtotal, lead_minutes
                FROM delivery.delivery_zone
                WHERE restaurant_id = r.id
                  AND NOT p.paused AND schedule.is_open
                  AND public.ST_Covers(area, public.ST_SetSRID(public.ST_MakePoint(:longitude, :latitude), 4326))
                ORDER BY priority DESC, id ASC
                LIMIT 1
            ) z ON true
            """;

    private final JdbcClient jdbc;

    public record Policy(boolean paused, boolean open, Optional<DeliveryTariff> tariff) {}

    public Optional<Policy> findPolicy(long restaurantId, double longitude, double latitude, Instant now) {
        return queryAt("""
                SELECT p.paused, schedule.is_open, z.fee, z.minimum_subtotal, z.lead_minutes
                FROM delivery.restaurant r
                """ + POLICY_AT_DESTINATION + "WHERE r.id = :restaurantId AND r.active", longitude, latitude, now)
                .param("restaurantId", restaurantId)
                .query((row, index) -> {
                    var fee = row.getBigDecimal("fee");
                    var tariff = fee == null ? Optional.<DeliveryTariff>empty()
                            : Optional.of(new DeliveryTariff(fee, row.getBigDecimal("minimum_subtotal"),
                                    row.getInt("lead_minutes")));
                    return new Policy(row.getBoolean("paused"), row.getBoolean("is_open"), tariff);
                }).optional();
    }

    public JdbcClient.StatementSpec queryAt(String sql, double longitude, double latitude, Instant now) {
        // Keep the JVM's timezone rules, including IDs PostgreSQL does not recognize.
        var offsets = new Integer[ZONE_IDS.length];
        for (int i = 0; i < ZONE_IDS.length; i++) {
            offsets[i] = ZONE_RULES[i].getOffset(now).getTotalSeconds();
        }
        return jdbc.sql(sql)
                .param("zoneIds", new SqlArrayValue("text", (Object[]) ZONE_IDS))
                .param("offsetSeconds", new SqlArrayValue("integer", (Object[]) offsets))
                .param("longitude", longitude)
                .param("latitude", latitude)
                .param("now", now.truncatedTo(ChronoUnit.MICROS).atOffset(ZoneOffset.UTC));
    }
}
