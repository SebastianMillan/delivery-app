package com.deliverysl.luxurydelivery.payment;

import com.deliverysl.luxurydelivery.order.service.CheckoutRefundPort;
import com.deliverysl.luxurydelivery.order.service.CheckoutRefundPort.VerifiedRefund;
import com.deliverysl.luxurydelivery.payment.StripeCheckoutAdapter.Failure;
import com.deliverysl.luxurydelivery.payment.StripeCheckoutAdapter.ProviderFailure;
import com.deliverysl.luxurydelivery.payment.StripeRefundAdapter.Status;
import com.deliverysl.luxurydelivery.payment.StripeRefundStore.Work;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.InstantSource;
import java.util.Locale;

import static com.deliverysl.luxurydelivery.order.model.CheckoutAttempt.RefundStatus.REFUNDED;
import static com.deliverysl.luxurydelivery.order.model.CheckoutAttempt.RefundStatus.REFUND_FAILED;

final class StripeRefundWorker {
    private static final Logger log = LoggerFactory.getLogger(StripeRefundWorker.class);

    private final StripeRefundStore store;
    private final StripeRefundAdapter stripe;
    private final String account;
    private final CheckoutRefundPort orders;
    private final InstantSource time;

    StripeRefundWorker(StripeRefundStore store, StripeCheckoutAdapter stripe, CheckoutRefundPort orders,
                       InstantSource time) {
        this.store = store;
        this.stripe = stripe.refunds();
        this.account = stripe.accountId();
        this.orders = orders;
        this.time = time;
    }

    @Scheduled(fixedDelayString = "${delivery.payments.stripe.poll-delay-ms:1000}",
               initialDelayString = "${delivery.payments.stripe.poll-delay-ms:1000}")
    public void runNext() {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Stripe refund work must start outside a transaction");
        }
        store.enqueue(account);
        store.claim(account).ifPresent(work -> {
            try {
                process(work);
            } catch (ProviderFailure failure) {
                store.defer(work, failure.reason().name());
            } catch (RuntimeException failure) {
                log.warn("Stripe refund work will retry ({}: {})", work.checkoutId(),
                        failure.getClass().getSimpleName());
                store.defer(work, "LOCAL_ERROR");
            }
        });
    }

    private void process(Work work) {
        if (work.status() != null && work.status().terminal()) {
            project(work, work.status());
            return;
        }
        boolean fullAmountAvailable = stripe.canRefundFullAmount(work.target());
        String refundId = work.refundId();
        if (refundId == null) {
            refundId = stripe.find(work.target()).orElseGet(() -> submit(work, fullAmountAvailable));
            if (!store.link(work, refundId)) {
                return;
            }
        }
        Status status = stripe.read(work.target(), refundId);
        if (store.observe(work, status) && status.terminal()) {
            project(work, status);
        } else {
            store.defer(work, null);
        }
    }

    private String submit(Work work, boolean fullAmountAvailable) {
        if (!fullAmountAvailable) {
            throw new ProviderFailure(Failure.MISMATCH);
        }
        var firstSubmission = store.reserveSubmission(work, time.instant())
                .orElseThrow(() -> new ProviderFailure(Failure.RECONCILIATION_REQUIRED));
        return stripe.create(work.target(), firstSubmission);
    }

    private void project(Work work, Status status) {
        var target = work.target();
        orders.apply(new VerifiedRefund(work.checkoutId(), work.paymentReference(), work.orderId(),
                target.chargeId(), target.amount(), target.currency().toUpperCase(Locale.ROOT),
                status == Status.SUCCEEDED ? REFUNDED : REFUND_FAILED));
        store.finish(work);
    }
}
