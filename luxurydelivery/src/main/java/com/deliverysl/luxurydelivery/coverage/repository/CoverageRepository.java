package com.deliverysl.luxurydelivery.coverage.repository;

import com.deliverysl.luxurydelivery.coverage.model.DeliveryTariff;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.SqlArrayValue;
import org.springframework.stereotype.Repository;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.time.zone.ZoneRules;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

@Repository
@Profile("postgres")
@RequiredArgsConstructor
public class CoverageRepository {

    private static final Map<String, ZoneRules> NAMED_ZONES = ZoneId.getAvailableZoneIds().stream()
            .collect(Collectors.toUnmodifiableMap(Function.identity(), id -> ZoneId.of(id).getRules()));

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
        var configuredZones = jdbc.sql("SELECT time_zone FROM delivery.delivery_policy WHERE restaurant_id = :restaurantId")
                .param("restaurantId", restaurantId).query(String.class).list();
        return queryAt("""
                SELECT p.paused, schedule.is_open, z.fee, z.minimum_subtotal, z.lead_minutes
                FROM delivery.restaurant r
                """ + POLICY_AT_DESTINATION + "WHERE r.id = :restaurantId AND r.active", longitude, latitude, now, configuredZones)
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
        var configuredZones = jdbc.sql("SELECT DISTINCT time_zone FROM delivery.delivery_policy").query(String.class).list();
        return queryAt(sql, longitude, latitude, now, configuredZones);
    }

    private JdbcClient.StatementSpec queryAt(String sql, double longitude, double latitude, Instant now,
                                            List<String> configuredZones) {
        var offsets = new LinkedHashMap<String, Integer>();
        // Keep all administratively selectable zones even if a policy changes after the lookup.
        NAMED_ZONES.forEach((id, rules) -> offsets.put(id, rules.getOffset(now).getTotalSeconds()));
        for (String id : configuredZones) {
            try {
                offsets.computeIfAbsent(id, zone -> ZoneId.of(zone).getRules().getOffset(now).getTotalSeconds());
            } catch (DateTimeException ignored) {
                // A malformed stored zone leaves that policy unavailable.
            }
        }
        return jdbc.sql(sql)
                .param("zoneIds", new SqlArrayValue("text", offsets.keySet().toArray()))
                .param("offsetSeconds", new SqlArrayValue("integer", offsets.values().toArray()))
                .param("longitude", longitude)
                .param("latitude", latitude)
                .param("now", now.truncatedTo(ChronoUnit.MICROS).atOffset(ZoneOffset.UTC));
    }
}
