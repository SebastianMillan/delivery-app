package com.deliverysl.luxurydelivery.coverage;

import com.deliverysl.luxurydelivery.coverage.service.DeliveryEligibility.Eligible;
import com.deliverysl.luxurydelivery.coverage.service.DeliveryEligibility.Ineligible;
import com.deliverysl.luxurydelivery.coverage.service.VerifiedDeliveryCoverage;
import com.deliverysl.luxurydelivery.coverage.service.VerifiedDeliveryCoverage.VerifiedPoint;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalTime;

import static com.deliverysl.luxurydelivery.coverage.service.DeliveryEligibility.Reason.*;
import static org.assertj.core.api.Assertions.assertThat;

// With BASE-02 and DB_URL, DB_USER and DB_PASSWORD for an isolated PostGIS database:
// ./mvnw -Dcat02.postgres.tests=true -Dtest=PostgresDeliveryCoverageTests test
@EnabledIfSystemProperty(named = "cat02.postgres.tests", matches = "true")
@SpringBootTest(properties = "jwt.secret=local-test-signing-key-not-for-runtime")
@ActiveProfiles("postgres")
@Transactional
class PostgresDeliveryCoverageTests {

    private static final String ZONE = "POLYGON((0 0,4 0,4 4,0 4,0 0))";
    private static final VerifiedPoint INSIDE = new VerifiedPoint(2, 1);
    private static final Instant SUNDAY = Instant.parse("2030-01-20T12:00:00Z");

    @Autowired
    private JdbcClient jdbc;
    @Autowired
    private VerifiedDeliveryCoverage coverage;

    private long restaurantId;

    @BeforeEach
    void configureRestaurant() {
        restaurantId = restaurant("Europe/Madrid");
    }

    @Test
    void coversPolygonEdgesAndUsesTheHighestPriorityThenLowestIdWithinTheRestaurant() {
        opening(7, "00:00", "00:00");
        zone(restaurantId, ZONE, 10, "4.50", "0.00", 30);
        zone(restaurantId, """
                POLYGON((0 0,4 0,4 4,0 4,0 0),(1 1,1 3,3 3,3 1,1 1))
                """.strip(), 20, "2.50", "10.00", 40);
        zone(restaurantId, ZONE, 20, "3.25", "0.00", 30);
        zone(restaurant("Europe/Madrid"), ZONE, 30, "9.50", "0.00", 50);

        assertOffer(new VerifiedPoint(0, 2), "2.50"); // external edge
        assertOffer(INSIDE, "2.50");                  // hole edge
        assertOffer(new VerifiedPoint(2, 2), "3.25"); // inside the hole
        assertThat(coverage.check(restaurantId, new VerifiedPoint(-0.001, 2), SUNDAY))
                .isEqualTo(new Ineligible(OUTSIDE_ZONE));
    }

    @Test
    void discoveryAndQuoteShareTheTariffAndOnlyQuoteRequiresTheMinimum() {
        opening(7, "00:00", "00:00");
        zone(restaurantId, ZONE, 1, "1.50", "0.00", 20);
        zone(restaurantId, ZONE, 2, "2.50", "10.00", 40);

        var offer = (Eligible) coverage.check(restaurantId, INSIDE, SUNDAY);
        assertThat(offer.tariff().fee()).isEqualByComparingTo("2.50");
        assertThat(offer.tariff().minimumSubtotal()).isEqualByComparingTo("10.00");
        assertThat(offer.estimatedFrom()).isEqualTo(Instant.parse("2030-01-20T12:40:00Z"));
        assertThat(offer.estimatedUntil()).isEqualTo(Instant.parse("2030-01-20T12:55:00Z"));
        assertThat(coverage.checkForQuote(restaurantId, INSIDE, SUNDAY, new BigDecimal("9.99")))
                .isEqualTo(new Ineligible(BELOW_MINIMUM));
        assertThat(coverage.checkForQuote(restaurantId, INSIDE, SUNDAY, new BigDecimal("10.00")))
                .isEqualTo(offer);
    }

    @Test
    void appliesWeeklyOvernightHoursToTheNextDayAcrossTheWeekBoundary() {
        jdbc.sql("UPDATE delivery_policy SET time_zone = 'Atlantic/Canary' WHERE restaurant_id = :id")
                .param("id", restaurantId).update();
        opening(7, "12:00", "14:00");
        opening(7, "22:00", "02:00");
        zone(restaurantId, ZONE, 1, "2.50", "0.00", 40);

        assertOpenAt("2030-01-20T12:00:00Z");
        assertClosedAt("2030-01-20T21:59:59Z");
        assertOpenAt("2030-01-20T22:00:00Z");
        assertOpenAt("2030-01-21T01:59:59Z");
        assertClosedAt("2030-01-21T02:00:00Z");
        assertClosedAt("2030-01-21T22:00:00Z");
    }

    @Test
    void usesTheSiteWallClockWhenAnHourIsSkippedOrRepeated() {
        opening(7, "02:15", "03:15");
        zone(restaurantId, ZONE, 1, "2.50", "0.00", 40);

        assertClosedAt("2030-03-31T00:59:59Z");
        assertOpenAt("2030-03-31T01:00:00Z");
        assertClosedAt("2030-03-31T01:15:00Z");
        assertOpenAt("2030-10-27T00:15:00Z");
        assertClosedAt("2030-10-27T01:00:00Z");
        assertOpenAt("2030-10-27T01:15:00Z");
        assertClosedAt("2030-10-27T02:15:00Z");
    }

    @Test
    void preservesJavaTimeZoneIdsThatNeedNotExistInPostgres() {
        jdbc.sql("UPDATE delivery_policy SET time_zone = 'SystemV/EST5' WHERE restaurant_id = :id")
                .param("id", restaurantId).update();
        opening(7, "07:00", "08:00");
        zone(restaurantId, ZONE, 1, "2.50", "0.00", 40);

        assertOpenAt("2030-01-20T12:00:00Z");
        assertClosedAt("2030-01-20T13:00:00Z");
    }

    @ParameterizedTest
    @CsvSource({
            "Z,2030-01-20T12:00:00Z,2030-01-20T13:00:00Z",
            "+01:30,2030-01-20T10:30:00Z,2030-01-20T11:30:00Z",
            "UTC+01:30,2030-01-20T10:30:00Z,2030-01-20T11:30:00Z",
            "GMT-01:30:15,2030-01-20T13:30:15Z,2030-01-20T14:30:15Z"
    })
    void quotesAtTheLocalOpeningOfHistoricallyConfiguredOffsets(String zoneId, Instant start, Instant end) {
        jdbc.sql("UPDATE delivery_policy SET time_zone = :zone WHERE restaurant_id = :id")
                .param("zone", zoneId).param("id", restaurantId).update();
        opening(7, "12:00", "13:00");
        zone(restaurantId, ZONE, 1, "2.50", "10.00", 40);

        assertThat(coverage.checkForQuote(restaurantId, INSIDE, start, BigDecimal.TEN)).isInstanceOf(Eligible.class);
        assertThat(coverage.checkForQuote(restaurantId, INSIDE, start, BigDecimal.ONE))
                .isEqualTo(new Ineligible(BELOW_MINIMUM));
        assertThat(coverage.checkForQuote(restaurantId, INSIDE, end, BigDecimal.TEN)).isEqualTo(new Ineligible(CLOSED));
        jdbc.sql("UPDATE delivery_policy SET paused = true WHERE restaurant_id = :id").param("id", restaurantId).update();
        assertThat(coverage.checkForQuote(restaurantId, INSIDE, end, BigDecimal.TEN)).isEqualTo(new Ineligible(PAUSED));
    }

    @Test
    void aClosureOverridesOpenHoursAndAPauseTakesPrecedence() {
        opening(7, "00:00", "00:00");
        zone(restaurantId, ZONE, 1, "2.50", "0.00", 40);
        jdbc.sql("""
                INSERT INTO delivery_closure VALUES (:id, '2030-01-20T12:00:00Z', '2030-01-20T13:00:00Z')
                """).param("id", restaurantId).update();

        assertOpenAt("2030-01-20T11:59:59Z");
        assertClosedAt("2030-01-20T12:00:00Z");
        assertOpenAt("2030-01-20T13:00:00Z");
        jdbc.sql("UPDATE delivery_policy SET paused = true WHERE restaurant_id = :id")
                .param("id", restaurantId).update();
        assertThat(coverage.check(restaurantId, INSIDE, SUNDAY)).isEqualTo(new Ineligible(PAUSED));
        assertThat(coverage.checkForQuote(restaurantId, INSIDE, SUNDAY, BigDecimal.TEN))
                .isEqualTo(new Ineligible(PAUSED));
    }

    @Test
    void missingHoursAndInactiveRestaurantsCannotServeEvenWithAZone() {
        zone(restaurantId, ZONE, 1, "2.50", "0.00", 40);
        assertThat(coverage.check(restaurantId, INSIDE, SUNDAY)).isEqualTo(new Ineligible(CLOSED));

        opening(7, "00:00", "00:00");
        jdbc.sql("UPDATE restaurant SET active = false WHERE id = :id").param("id", restaurantId).update();
        assertThat(coverage.check(restaurantId, INSIDE, SUNDAY)).isEqualTo(new Ineligible(CLOSED));
    }

    private void assertOffer(VerifiedPoint point, String fee) {
        var offer = (Eligible) coverage.check(restaurantId, point, SUNDAY);
        assertThat(offer.tariff().fee()).isEqualByComparingTo(fee);
    }

    private void assertOpenAt(String instant) {
        assertThat(coverage.check(restaurantId, INSIDE, Instant.parse(instant))).isInstanceOf(Eligible.class);
    }

    private void assertClosedAt(String instant) {
        assertThat(coverage.check(restaurantId, INSIDE, Instant.parse(instant))).isEqualTo(new Ineligible(CLOSED));
    }

    private long restaurant(String timeZone) {
        long id = jdbc.sql("INSERT INTO restaurant (name, active, rating) VALUES ('Fixture CAT-02', true, 0) RETURNING id")
                .query(Long.class).single();
        jdbc.sql("INSERT INTO delivery_policy (restaurant_id, time_zone) VALUES (:id, :timeZone)")
                .param("id", id).param("timeZone", timeZone).update();
        return id;
    }

    private void opening(int day, String opensAt, String closesAt) {
        jdbc.sql("INSERT INTO delivery_opening VALUES (:id, :day, :opensAt, :closesAt)")
                .param("id", restaurantId).param("day", day)
                .param("opensAt", LocalTime.parse(opensAt)).param("closesAt", LocalTime.parse(closesAt)).update();
    }

    private void zone(long id, String area, int priority, String fee, String minimum, int leadMinutes) {
        jdbc.sql("""
                INSERT INTO delivery_zone (restaurant_id, area, priority, fee, minimum_subtotal, lead_minutes)
                VALUES (:id, public.ST_Multi(public.ST_GeomFromText(:area, 4326)), :priority, :fee, :minimum, :lead)
                """).param("id", id).param("area", area).param("priority", priority)
                .param("fee", new BigDecimal(fee)).param("minimum", new BigDecimal(minimum))
                .param("lead", leadMinutes).update();
    }
}
