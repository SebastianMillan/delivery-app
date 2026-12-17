package com.deliverysl.luxurydelivery.payment;

import com.deliverysl.luxurydelivery.order.service.CheckoutPaymentPort;
import com.deliverysl.luxurydelivery.order.service.CheckoutPaymentPort.VerifiedCapture;
import com.deliverysl.luxurydelivery.payment.StripeCheckoutAdapter.Captured;
import com.deliverysl.luxurydelivery.payment.StripeCheckoutAdapter.ProviderFailure;
import com.deliverysl.luxurydelivery.payment.StripeCheckoutAdapter.Uncaptured;
import com.deliverysl.luxurydelivery.payment.StripePaymentStore.Work;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.InstantSource;
import java.time.temporal.ChronoUnit;
import java.util.Objects;

final class StripeCheckoutWorker {
    private static final Logger log = LoggerFactory.getLogger(StripeCheckoutWorker.class);

    private final StripePaymentStore store;
    private final StripeCheckoutAdapter stripe;
    private final CheckoutPaymentPort orders;
    private final InstantSource time;

    StripeCheckoutWorker(StripePaymentStore store, StripeCheckoutAdapter stripe, CheckoutPaymentPort orders,
                         InstantSource time) {
        this.store = store;
        this.stripe = stripe;
        this.orders = orders;
        this.time = time;
    }

    @Scheduled(fixedDelayString = "${delivery.payments.stripe.poll-delay-ms:1000}",
               initialDelayString = "${delivery.payments.stripe.poll-delay-ms:1000}")
    public void runNext() {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Stripe payment work must start outside a transaction");
        }
        store.claim(stripe.accountId(), time.instant()).ifPresent(work -> {
            try {
                process(work);
            } catch (ProviderFailure failure) {
                boolean blockCreation = switch (failure.reason()) {
                    case CREATE_REJECTED, RECONCILIATION_REQUIRED, MISMATCH -> true;
                    default -> false;
                };
                store.defer(work, failure.reason().name(), blockCreation);
            } catch (RuntimeException failure) {
                log.warn("Stripe payment work will retry ({}: {})", work.snapshot().checkoutId(),
                        failure.getClass().getSimpleName());
                store.defer(work, "LOCAL_ERROR", false);
            }
        });
    }

    private void process(Work work) {
        if (work.evidence() != null) {
            applyCapture(work, work.evidence());
            return;
        }
        String sessionId = work.sessionId();
        if (sessionId == null) {
            var notices = store.notifiedSessions(work);
            if (notices.size() > 1) {
                store.defer(work, "MISMATCH", true);
                return;
            }
            if (notices.isEmpty()) {
                if (work.firstSubmittedAt() == null) {
                    // The claim blocked creation without ever issuing a submission marker.
                    expireAttempt(work);
                    return;
                }
                var session = stripe.createSession(work.snapshot(), work.firstSubmittedAt());
                store.link(work, session.sessionId(), Objects.toString(session.paymentUrl(), null));
                store.defer(work, null, false);
                return;
            }
            sessionId = notices.getFirst();
        }

        switch (stripe.reconcile(work.snapshot(), sessionId)) {
            case Captured captured -> {
                var evidence = new VerifiedCapture(captured.checkoutId(), work.reference(), captured.chargeId(),
                        captured.totalMinor(), captured.currency(), captured.verifiedAt().truncatedTo(ChronoUnit.MICROS));
                // Commit the evidence before ORD so its replay keeps the timestamp even if ORD rolls back.
                if (store.saveFirstEvidence(work, captured, evidence)) {
                    applyCapture(work, evidence);
                }
            }
            case Uncaptured uncaptured -> {
                if (store.link(work, sessionId, null)) {
                    if (uncaptured == Uncaptured.EXPIRED) {
                        expireAttempt(work);
                    } else {
                        store.defer(work, null, false);
                    }
                }
            }
        }
    }

    private void applyCapture(Work work, VerifiedCapture evidence) {
        orders.confirm(evidence);
        store.finish(work);
    }

    private void expireAttempt(Work work) {
        orders.expire(work.snapshot().checkoutId(), work.reference());
        store.finish(work);
    }
}
