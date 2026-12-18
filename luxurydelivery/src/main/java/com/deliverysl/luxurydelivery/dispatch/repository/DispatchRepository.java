package com.deliverysl.luxurydelivery.dispatch.repository;

import com.deliverysl.luxurydelivery.dispatch.dto.DispatchOfferDTO;
import com.deliverysl.luxurydelivery.dispatch.dto.DispatchOfferDTO.Status;
import com.deliverysl.luxurydelivery.dispatch.dto.EligibleRider;
import com.deliverysl.luxurydelivery.user.model.AccessRole;
import com.deliverysl.luxurydelivery.utils.DefaultsIds;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Repository
@Profile("postgres")
@RequiredArgsConstructor
public class DispatchRepository {
    private static final String CAN_OFFER = """
            o.state_order IN ('IN_KITCHEN', 'READY') AND o.rider_id IS NULL AND o.open_incident IS NULL
            AND NOT EXISTS (SELECT 1 FROM dispatch_offer assigned WHERE assigned.order_id = o.id
                            AND assigned.assignment_id IS NOT NULL AND assigned.released_at IS NULL)
            """;
    private static final String HAS_CAPACITY = """
            NOT EXISTS (SELECT 1 FROM dispatch_offer assigned WHERE assigned.rider_id = a.rider_id
                        AND assigned.assignment_id IS NOT NULL AND assigned.released_at IS NULL)
            AND NOT EXISTS (SELECT 1 FROM orders current_order WHERE current_order.rider_id = a.rider_id
                            AND current_order.active
                            AND current_order.state_order IN ('PENDING', 'IN_KITCHEN', 'READY', 'ON_DELIVERY'))
            """;
    private static final String ELIGIBLE_SHIFT = "a.restaurant_id = :site AND a.available AND " + HAS_CAPACITY;
    private static final String OFFER = """
            SELECT f.*, (f.status = 'PENDING' AND f.expires_at <= statement_timestamp()) AS overdue
            FROM dispatch_offer f
            """;
    private static final RowMapper<StoredOffer> MAP_OFFER = (rs, row) -> new StoredOffer(
            new DispatchOfferDTO(rs.getObject("id", UUID.class), rs.getString("order_id"), rs.getString("rider_id"),
                    rs.getString("restaurant_id"), rs.getObject("expires_at", OffsetDateTime.class).toInstant(),
                    rs.getBoolean("overdue") ? Status.EXPIRED : Status.valueOf(rs.getString("status")),
                    rs.getLong("version") + (rs.getBoolean("overdue") ? 1 : 0),
                    rs.getObject("assignment_id", UUID.class)),
            rs.getLong("issue_order_version"), rs.getObject("response_request_id", UUID.class),
            rs.getObject("response_offer_version", Long.class));

    private final JdbcClient jdbc;

    public Optional<OrderSnapshot> findOrder(long orderId, List<Long> restaurantIds, boolean lock) {
        String scope = """
                FROM orders o JOIN restaurant r ON r.id = o.restaurant_id
                WHERE o.id = :order AND o.active AND r.active AND o.restaurant_id IN (:restaurants)
                """;
        if (lock && jdbc.sql("SELECT o.id " + scope + "FOR NO KEY UPDATE OF o FOR SHARE OF r")
                .param("order", orderId).param("restaurants", restaurantIds).query(Long.class).optional().isEmpty()) {
            return Optional.empty();
        }
        // After waiting for the order lock, take a fresh snapshot of assignments made by its previous holder.
        return jdbc.sql("SELECT o.restaurant_id, o.version, (" + CAN_OFFER + ") AS offerable " + scope)
                .param("order", orderId).param("restaurants", restaurantIds)
                .query((rs, row) -> new OrderSnapshot(rs.getLong("restaurant_id"), rs.getLong("version"),
                        rs.getBoolean("offerable"))).optional();
    }

    public Optional<Shift> findShift(long riderId) {
        return jdbc.sql("SELECT restaurant_id, available FROM dispatch_availability WHERE rider_id = :rider")
                .param("rider", riderId)
                .query((rs, row) -> new Shift(rs.getLong("restaurant_id"), rs.getBoolean("available"))).optional();
    }

    public List<Long> activeRestaurants() {
        return jdbc.sql("SELECT id FROM restaurant WHERE active AND id <> :technical ORDER BY id LIMIT 2")
                .param("technical", DefaultsIds.DEFAULT_RESTAURANT_ID).query(Long.class).list();
    }

    public boolean activeRestaurant(long restaurantId) {
        return jdbc.sql("SELECT id FROM restaurant WHERE id = :id AND id <> :technical AND active FOR SHARE")
                .param("id", restaurantId).param("technical", DefaultsIds.DEFAULT_RESTAURANT_ID)
                .query(Long.class).optional().isPresent();
    }

    public void saveShift(long riderId, long restaurantId, boolean available) {
        jdbc.sql("""
                INSERT INTO dispatch_availability (rider_id, restaurant_id, available) VALUES (:rider, :site, :available)
                ON CONFLICT (rider_id) DO UPDATE SET restaurant_id = excluded.restaurant_id, available = excluded.available
                """).param("rider", riderId).param("site", restaurantId).param("available", available).update();
    }

    public void invalidateForRider(long riderId) {
        invalidatePending("rider_id", riderId);
    }

    public boolean eligible(long riderId, long restaurantId) {
        return jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM dispatch_availability a WHERE a.rider_id = :rider AND
                """ + ELIGIBLE_SHIFT + ")").param("rider", riderId).param("site", restaurantId)
                .query(Boolean.class).single();
    }

    public List<EligibleRider> listEligibleRiders(long restaurantId, int page, int size) {
        // Apply AccessScopeService's active-account and global-grant checks before paginating.
        return jdbc.sql("""
                SELECT a.rider_id FROM dispatch_availability a
                JOIN usuario u ON u.id = a.rider_id
                JOIN global_role_grant g ON g.user_id = u.id AND g.role = :role
                WHERE u.active AND u.account_non_locked AND u.account_non_expired AND u.credentials_non_expired AND
                """ + ELIGIBLE_SHIFT + """
                ORDER BY a.rider_id LIMIT :limit OFFSET :offset
                """).param("site", restaurantId).param("role", AccessRole.RIDER.name())
                .param("limit", size + 1).param("offset", (long) page * size)
                .query((row, i) -> new EligibleRider(row.getString("rider_id"))).list();
    }

    public Optional<StoredOffer> findIssued(long orderId, long issuerId, UUID requestId) {
        return jdbc.sql(OFFER + "WHERE f.order_id = :order AND f.issued_by = :issuer AND f.issue_request_id = :request")
                .param("order", orderId).param("issuer", issuerId).param("request", requestId)
                .query(MAP_OFFER).optional();
    }

    public Optional<StoredOffer> issue(long orderId, long riderId, long restaurantId, long issuerId, UUID requestId,
                                       long orderVersion) {
        jdbc.sql("""
                UPDATE dispatch_offer SET status = 'EXPIRED', version = version + 1
                WHERE order_id = :order AND rider_id = :rider AND status = 'PENDING'
                  AND expires_at <= statement_timestamp()
                """).param("order", orderId).param("rider", riderId).update();
        return jdbc.sql("""
                INSERT INTO dispatch_offer (id, order_id, rider_id, restaurant_id, issued_by, issue_request_id,
                                            issue_order_version, expires_at)
                VALUES (:id, :order, :rider, :site, :issuer, :request, :version, statement_timestamp() + interval '2 minutes')
                ON CONFLICT (order_id, rider_id) WHERE status = 'PENDING' DO NOTHING
                RETURNING *, false AS overdue
                """).param("id", UUID.randomUUID()).param("order", orderId).param("rider", riderId)
                .param("site", restaurantId).param("issuer", issuerId).param("request", requestId)
                .param("version", orderVersion).query(MAP_OFFER).optional();
    }

    public List<DispatchOfferDTO> listForOrder(long orderId, int page, int size) {
        return jdbc.sql(OFFER + """
                WHERE f.order_id = :order ORDER BY f.expires_at DESC, f.id DESC LIMIT :limit OFFSET :offset
                """).param("order", orderId).param("limit", size + 1).param("offset", (long) page * size)
                .query(MAP_OFFER).list().stream().map(StoredOffer::offer).toList();
    }

    public List<DispatchOfferDTO> listForRider(long riderId, int page, int size) {
        return jdbc.sql(OFFER + """
                JOIN dispatch_availability a ON a.rider_id = f.rider_id AND a.restaurant_id = f.restaurant_id
                JOIN restaurant r ON r.id = f.restaurant_id
                JOIN orders o ON o.id = f.order_id AND o.restaurant_id = f.restaurant_id
                WHERE f.rider_id = :rider AND f.status = 'PENDING' AND f.expires_at > statement_timestamp()
                  AND a.available AND r.active AND o.active AND
                """ + CAN_OFFER + "AND " + HAS_CAPACITY + """
                ORDER BY f.expires_at DESC, f.id DESC LIMIT :limit OFFSET :offset
                """).param("rider", riderId).param("limit", size + 1).param("offset", (long) page * size)
                .query(MAP_OFFER).list().stream().map(StoredOffer::offer).toList();
    }

    public Optional<StoredOffer> findForRider(UUID id, long riderId) {
        return jdbc.sql(OFFER + "WHERE f.id = :id AND f.rider_id = :rider")
                .param("id", id).param("rider", riderId).query(MAP_OFFER).optional();
    }

    public Optional<StoredOffer> resolve(UUID id, Status status, UUID requestId, long version, UUID assignmentId) {
        return jdbc.sql("""
                UPDATE dispatch_offer
                SET status = :status, response_request_id = :request, response_offer_version = :version,
                    version = version + 1, assignment_id = :assignment
                WHERE id = :id AND status = 'PENDING' AND version = :version AND expires_at > clock_timestamp()
                RETURNING *, false AS overdue
                """).param("id", id).param("status", status.name()).param("request", requestId)
                .param("version", version).param("assignment", assignmentId).query(MAP_OFFER).optional();
    }

    public void invalidateForOrder(long orderId) {
        invalidatePending("order_id", orderId);
    }

    public void releaseForOrder(long orderId) {
        jdbc.sql("""
                UPDATE dispatch_offer SET released_at = clock_timestamp()
                WHERE order_id = :order AND assignment_id IS NOT NULL AND released_at IS NULL
                """).param("order", orderId).update();
        invalidateForOrder(orderId);
    }

    public boolean hasActiveReservation(long orderId, long riderId) {
        return jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM dispatch_offer
                               WHERE order_id = :order AND assignment_id IS NOT NULL AND released_at IS NULL)
                    OR EXISTS (SELECT 1 FROM dispatch_offer
                               WHERE rider_id = :rider AND assignment_id IS NOT NULL AND released_at IS NULL)
                """).param("order", orderId).param("rider", riderId).query(Boolean.class).single();
    }

    public Optional<Assignment> assignmentForRider(UUID id, long riderId) {
        return assignment("f.assignment_id = :id AND f.rider_id = :owner", Map.of("id", id, "owner", riderId));
    }

    public Optional<Assignment> activeAssignmentForRider(long riderId) {
        return assignment("f.rider_id = :owner AND f.released_at IS NULL", Map.of("owner", riderId));
    }

    public Optional<Assignment> activeAssignmentForOrder(long orderId) {
        return assignment("f.order_id = :owner AND f.released_at IS NULL", Map.of("owner", orderId));
    }

    public Optional<Assignment> activeAssignmentById(UUID id) {
        return assignment("f.assignment_id = :id AND f.released_at IS NULL", Map.of("id", id));
    }

    private Optional<Assignment> assignment(String scope, Map<String, ?> parameters) {
        return jdbc.sql("""
                SELECT f.assignment_id, f.order_id, f.rider_id, f.restaurant_id, f.released_at IS NULL AS active
                FROM dispatch_offer f WHERE f.assignment_id IS NOT NULL AND
                """ + scope).params(parameters).query((row, i) -> new Assignment(row.getObject("assignment_id", UUID.class),
                row.getLong("order_id"), row.getLong("rider_id"), row.getLong("restaurant_id"),
                row.getBoolean("active"))).optional();
    }

    public boolean protectsLegacyDelivery(long orderId, boolean proofEnabled) {
        return jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM dispatch_offer f
                    LEFT JOIN dispatch_delivery_proof p USING (assignment_id)
                    WHERE f.order_id = :order AND f.assignment_id IS NOT NULL AND f.released_at IS NULL
                      AND (:enabled OR p.assignment_id IS NOT NULL))
                """).param("order", orderId).param("enabled", proofEnabled).query(Boolean.class).single();
    }

    private void invalidatePending(String column, long id) {
        // Going offline and accepting on other orders can touch shared offers; take locks in the same order.
        jdbc.sql("""
                WITH targets AS (
                    SELECT id FROM dispatch_offer WHERE status = 'PENDING' AND %s = :id ORDER BY id FOR UPDATE
                )
                UPDATE dispatch_offer offer SET version = version + 1,
                    status = CASE WHEN expires_at <= clock_timestamp() THEN 'EXPIRED' ELSE 'INVALIDATED' END
                FROM targets WHERE offer.id = targets.id
                """.formatted(column)).param("id", id).update();
    }

    public int expireDue() {
        return jdbc.sql("""
                WITH due AS (
                    SELECT id FROM dispatch_offer WHERE status = 'PENDING' AND expires_at <= statement_timestamp()
                    ORDER BY expires_at, id LIMIT 200 FOR UPDATE SKIP LOCKED
                )
                UPDATE dispatch_offer offer SET status = 'EXPIRED', version = version + 1
                FROM due WHERE offer.id = due.id
                """).update();
    }

    public record OrderSnapshot(long restaurantId, long version, boolean offerable) {}
    public record Shift(long restaurantId, boolean available) {}
    public record Assignment(UUID id, long orderId, long riderId, long restaurantId, boolean active) {}
    public record StoredOffer(DispatchOfferDTO offer, long issueOrderVersion, UUID responseRequestId,
                              Long responseOfferVersion) {}
}
