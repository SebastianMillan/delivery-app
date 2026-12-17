package com.deliverysl.luxurydelivery.payment;

import com.deliverysl.luxurydelivery.order.service.CheckoutPaymentPort.PaymentTarget;
import com.deliverysl.luxurydelivery.order.service.CheckoutPaymentPort.VerifiedCapture;
import com.deliverysl.luxurydelivery.payment.StripeCheckoutAdapter.Captured;
import com.deliverysl.luxurydelivery.payment.StripeCheckoutAdapter.CheckoutNotice;
import com.deliverysl.luxurydelivery.payment.StripeCheckoutAdapter.Snapshot;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

final class StripePaymentStore {
    private final JdbcClient jdbc;

    StripePaymentStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    boolean exists(UUID checkoutId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM stripe_checkout_payment WHERE checkout_id = :id)")
                .param("id", checkoutId).query(Boolean.class).single();
    }

    void enqueue(PaymentTarget target, String account) {
        jdbc.sql("""
                INSERT INTO stripe_checkout_payment (checkout_id, payment_reference, stripe_account, amount_minor, currency, pay_by)
                VALUES (:id, :reference, :account, :amount, :currency, :payBy)
                ON CONFLICT (checkout_id) DO NOTHING
                """).param("id", target.checkoutId()).param("reference", target.paymentReference())
                .param("account", account).param("amount", target.amountMinor()).param("currency", target.currency())
                .param("payBy", timestamp(target.payBy())).update();
    }

    Optional<String> findUrl(UUID id, String account, Instant now) {
        return jdbc.sql("""
                SELECT payment_url FROM stripe_checkout_payment
                WHERE checkout_id = :id AND stripe_account = :account AND pay_by > :now
                  AND finished_at IS NULL AND charge_id IS NULL AND payment_url IS NOT NULL
                """).param("id", id).param("account", account).param("now", timestamp(now))
                .query(String.class).optional();
    }

    void receive(CheckoutNotice notice) {
        jdbc.sql("""
                INSERT INTO stripe_webhook_inbox (stripe_account, event_id, event_type, checkout_id, session_id)
                VALUES (:account, :event, :type, :checkout, :session)
                ON CONFLICT (stripe_account, event_id) DO NOTHING
                """).param("account", notice.stripeAccountId()).param("event", notice.eventId())
                .param("type", notice.type()).param("checkout", notice.checkoutId()).param("session", notice.sessionId())
                .update();
    }

    Optional<Work> claim(String account, Instant now) {
        UUID token = UUID.randomUUID();
        // A first late lease blocks creation without setting the marker for a possible prior submission.
        return jdbc.sql("""
                WITH candidate AS (
                    SELECT p.checkout_id FROM stripe_checkout_payment p
                    WHERE p.stripe_account = :account AND p.finished_at IS NULL
                      AND p.next_attempt_at <= statement_timestamp()
                      AND (p.lease_until IS NULL OR p.lease_until <= statement_timestamp())
                      AND (NOT p.creation_blocked OR p.first_submitted_at IS NULL OR p.session_id IS NOT NULL OR EXISTS (
                          SELECT 1 FROM stripe_webhook_inbox i
                          WHERE i.stripe_account = p.stripe_account AND i.checkout_id = p.checkout_id))
                    ORDER BY p.next_attempt_at, p.checkout_id
                    LIMIT 1 FOR UPDATE OF p SKIP LOCKED
                )
                UPDATE stripe_checkout_payment p
                SET lease_token = :token, lease_until = clock_timestamp() + interval '2 minutes',
                    first_submitted_at = CASE WHEN NOT p.creation_blocked AND p.pay_by > :now
                        THEN COALESCE(p.first_submitted_at, :now) ELSE p.first_submitted_at END,
                    creation_blocked = p.creation_blocked OR (p.first_submitted_at IS NULL AND p.pay_by <= :now)
                FROM candidate WHERE p.checkout_id = candidate.checkout_id
                RETURNING p.*
                """).param("account", account).param("token", token).param("now", timestamp(now))
                .query((row, index) -> work(row, token)).optional();
    }

    List<String> notifiedSessions(Work work) {
        return jdbc.sql("""
                SELECT DISTINCT session_id FROM stripe_webhook_inbox
                WHERE stripe_account = :account AND checkout_id = :id LIMIT 2
                """).param("account", work.snapshot().stripeAccountId()).param("id", work.snapshot().checkoutId())
                .query(String.class).list();
    }

    boolean link(Work work, String sessionId, String paymentUrl) {
        return forLease("""
                UPDATE stripe_checkout_payment
                SET session_id = :session, payment_url = COALESCE(:url, payment_url)
                WHERE checkout_id = :id AND lease_token = :token AND (session_id IS NULL OR session_id = :session)
                """, work).param("session", sessionId).param("url", paymentUrl).update() == 1;
    }

    boolean saveFirstEvidence(Work work, Captured captured, VerifiedCapture evidence) {
        return forLease("""
                UPDATE stripe_checkout_payment
                SET session_id = :session, payment_url = NULL, payment_intent_id = :intent, charge_id = :charge,
                    verified_at = :verified
                WHERE checkout_id = :id AND lease_token = :token AND verified_at IS NULL
                  AND (session_id IS NULL OR session_id = :session)
                """, work).param("session", captured.sessionId()).param("intent", captured.paymentIntentId())
                .param("charge", evidence.chargeReference()).param("verified", timestamp(evidence.capturedAt()))
                .update() == 1;
    }

    void finish(Work work) {
        forLease("""
                UPDATE stripe_checkout_payment SET finished_at = clock_timestamp(), payment_url = NULL,
                    lease_token = NULL, lease_until = NULL, last_failure = NULL
                WHERE checkout_id = :id AND lease_token = :token
                """, work).update();
    }

    void defer(Work work, String failure, boolean blockCreation) {
        forLease("""
                UPDATE stripe_checkout_payment SET next_attempt_at = clock_timestamp() +
                    CASE WHEN :failure IS NULL THEN interval '5 seconds' ELSE interval '30 seconds' END,
                    lease_token = NULL, lease_until = NULL, last_failure = :failure,
                    creation_blocked = creation_blocked OR :block
                WHERE checkout_id = :id AND lease_token = :token
                """, work).param("failure", failure, Types.VARCHAR).param("block", blockCreation).update();
    }

    private JdbcClient.StatementSpec forLease(String sql, Work work) {
        return jdbc.sql(sql).param("id", work.snapshot().checkoutId()).param("token", work.token());
    }

    private static Work work(ResultSet row, UUID token) throws SQLException {
        var snapshot = new Snapshot(row.getObject("checkout_id", UUID.class), row.getString("stripe_account"),
                row.getLong("amount_minor"), row.getString("currency"), instant(row, "pay_by"));
        UUID reference = row.getObject("payment_reference", UUID.class);
        String charge = row.getString("charge_id");
        VerifiedCapture evidence = charge == null ? null : new VerifiedCapture(snapshot.checkoutId(), reference,
                charge, snapshot.totalMinor(), snapshot.currency(), instant(row, "verified_at"));
        return new Work(snapshot, reference, instant(row, "first_submitted_at"), row.getString("session_id"), evidence, token);
    }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        var value = row.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static OffsetDateTime timestamp(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }

    record Work(Snapshot snapshot, UUID reference, Instant firstSubmittedAt, String sessionId,
                VerifiedCapture evidence, UUID token) {}
}
