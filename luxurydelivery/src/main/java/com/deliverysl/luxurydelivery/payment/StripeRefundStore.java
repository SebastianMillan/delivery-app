package com.deliverysl.luxurydelivery.payment;

import com.deliverysl.luxurydelivery.payment.StripeRefundAdapter.Status;
import com.deliverysl.luxurydelivery.payment.StripeRefundAdapter.Target;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

final class StripeRefundStore {
    private final JdbcClient jdbc;

    StripeRefundStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    void enqueue(String account) {
        jdbc.sql("""
                WITH queued AS (
                    INSERT INTO stripe_refund_operation (checkout_id, idempotency_key, reason)
                    SELECT p.checkout_id, 'checkout-refund:v1:' || p.checkout_id,
                        CASE WHEN a.order_id IS NULL THEN 'LATE_CAPTURE' ELSE 'KITCHEN_DEADLINE' END
                    FROM stripe_checkout_payment p
                    JOIN checkout_attempt a ON a.id = p.checkout_id AND a.payment_reference = p.payment_reference
                    LEFT JOIN orders o ON o.id = a.order_id AND o.checkout_id = a.id
                    WHERE p.stripe_account = :account AND p.finished_at IS NOT NULL AND p.verified_at IS NOT NULL
                      AND a.refund_status = 'REFUND_PENDING' AND a.charge_reference = p.charge_id
                      AND a.captured_at = p.verified_at
                      AND a.captured_amount_minor = p.amount_minor AND a.captured_currency = p.currency
                      AND ((a.order_id IS NULL AND a.status = 'CLOSED_UNFULFILLED')
                          OR (a.status = 'COMPLETED' AND o.verified_payment AND o.state_order = 'CANCELLED'
                              AND o.payment_status = 'REFUND_PENDING' AND EXISTS (
                                  SELECT FROM order_event e WHERE e.order_id = o.id AND e.action = 'CANCEL'
                                    AND e.actor_id IS NULL AND e.actor_role IS NULL
                                    AND e.occurred_at >= o.accept_by
                                    AND e.state_after = 'CANCELLED' AND e.payment_after = 'REFUND_PENDING')))
                      AND NOT EXISTS (SELECT FROM stripe_refund_operation r WHERE r.checkout_id = p.checkout_id)
                    ORDER BY p.verified_at, p.checkout_id LIMIT 20
                    ON CONFLICT (checkout_id) DO NOTHING RETURNING checkout_id
                )
                INSERT INTO stripe_refund_history (checkout_id, detail)
                SELECT checkout_id, 'REQUESTED' FROM queued
                """).param("account", account).update();
    }

    Optional<Work> claim(String account) {
        UUID token = UUID.randomUUID();
        return jdbc.sql("""
                WITH candidate AS (
                    SELECT r.checkout_id FROM stripe_refund_operation r
                    JOIN stripe_checkout_payment p ON p.checkout_id = r.checkout_id
                    WHERE p.stripe_account = :account AND r.finished_at IS NULL
                      AND r.next_attempt_at <= statement_timestamp()
                      AND (r.lease_until IS NULL OR r.lease_until <= statement_timestamp())
                    ORDER BY r.next_attempt_at, r.checkout_id
                    LIMIT 1 FOR UPDATE OF r SKIP LOCKED
                )
                UPDATE stripe_refund_operation r
                SET lease_token = :token, lease_until = clock_timestamp() + interval '2 minutes'
                FROM candidate c, stripe_checkout_payment p, checkout_attempt a
                WHERE r.checkout_id = c.checkout_id AND p.checkout_id = c.checkout_id AND a.id = c.checkout_id
                RETURNING r.checkout_id, p.payment_reference, a.order_id, r.stripe_refund_id, r.provider_status,
                    p.stripe_account, p.charge_id, p.payment_intent_id, p.amount_minor, p.currency, r.idempotency_key
                """).param("account", account).param("token", token).query((row, index) -> {
            var target = new Target(row.getString("stripe_account"), row.getString("charge_id"),
                    row.getString("payment_intent_id"), row.getLong("amount_minor"),
                    row.getString("currency").toLowerCase(Locale.ROOT), row.getString("idempotency_key"));
            String status = row.getString("provider_status");
            return new Work(row.getObject("checkout_id", UUID.class), row.getObject("payment_reference", UUID.class),
                    row.getObject("order_id", Long.class), row.getString("stripe_refund_id"),
                    status == null ? null : Status.valueOf(status), target, token);
        }).optional();
    }

    Optional<Instant> reserveSubmission(Work work, Instant now) {
        return forLease("""
                WITH submission AS (
                    UPDATE stripe_refund_operation SET first_submitted_at = COALESCE(first_submitted_at, :now)
                    WHERE checkout_id = :id AND lease_token = :token AND stripe_refund_id IS NULL
                      AND (first_submitted_at IS NULL OR first_submitted_at > :now - interval '23 hours')
                    RETURNING checkout_id, first_submitted_at
                ), logged AS (
                    INSERT INTO stripe_refund_history (checkout_id, detail)
                    SELECT checkout_id, 'SUBMISSION_RESERVED' FROM submission
                )
                SELECT first_submitted_at FROM submission
                """, work).param("now", now.atOffset(ZoneOffset.UTC)).query(OffsetDateTime.class)
                .optional().map(OffsetDateTime::toInstant);
    }

    boolean link(Work work, String refundId) {
        return forLease("""
                WITH linked AS (
                    UPDATE stripe_refund_operation SET stripe_refund_id = :refundId
                    WHERE checkout_id = :id AND lease_token = :token AND stripe_refund_id IS NULL
                    RETURNING checkout_id
                )
                INSERT INTO stripe_refund_history (checkout_id, detail)
                SELECT checkout_id, 'REFUND_LINKED' FROM linked
                """, work).param("refundId", refundId).update() == 1;
    }

    boolean observe(Work work, Status status) {
        return forLease("""
                WITH changed AS (
                    UPDATE stripe_refund_operation SET provider_status = :status
                    WHERE checkout_id = :id AND lease_token = :token AND provider_status IS DISTINCT FROM :status
                    RETURNING checkout_id
                )
                INSERT INTO stripe_refund_history (checkout_id, detail)
                SELECT checkout_id, :status FROM changed
                """, work).param("status", status.name()).update() == 1;
    }

    void defer(Work work, String failure) {
        forLease("""
                WITH previous AS (
                    SELECT checkout_id, last_failure FROM stripe_refund_operation
                    WHERE checkout_id = :id AND lease_token = :token FOR UPDATE
                ), deferred AS (
                    UPDATE stripe_refund_operation r SET next_attempt_at = clock_timestamp() +
                        CASE WHEN :failure IS NULL THEN interval '5 seconds' ELSE interval '30 seconds' END,
                        lease_token = NULL, lease_until = NULL, last_failure = :failure
                    FROM previous p WHERE r.checkout_id = p.checkout_id
                    RETURNING r.checkout_id, p.last_failure
                )
                INSERT INTO stripe_refund_history (checkout_id, detail)
                SELECT checkout_id, :failure FROM deferred
                WHERE :failure IS NOT NULL AND last_failure IS DISTINCT FROM :failure
                """, work).param("failure", failure, Types.VARCHAR).update();
    }

    void finish(Work work) {
        forLease("""
                WITH finished AS (
                    UPDATE stripe_refund_operation SET finished_at = clock_timestamp(), lease_token = NULL,
                        lease_until = NULL, last_failure = NULL
                    WHERE checkout_id = :id AND lease_token = :token RETURNING checkout_id
                )
                INSERT INTO stripe_refund_history (checkout_id, detail)
                SELECT checkout_id, 'PROJECTED' FROM finished
                """, work).update();
    }

    private JdbcClient.StatementSpec forLease(String sql, Work work) {
        return jdbc.sql(sql).param("id", work.checkoutId()).param("token", work.token());
    }

    record Work(UUID checkoutId, UUID paymentReference, Long orderId, String refundId, Status status,
                Target target, UUID token) {}
}
