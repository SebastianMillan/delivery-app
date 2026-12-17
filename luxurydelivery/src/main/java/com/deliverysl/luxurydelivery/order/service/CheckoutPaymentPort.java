package com.deliverysl.luxurydelivery.order.service;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Internal ORD/PAY boundary. PAY verifies provider account, session and capture before invoking confirm. */
public interface CheckoutPaymentPort {
    PaymentTarget prepare(UUID checkoutId);

    Confirmation confirm(VerifiedCapture capture);

    /** Releases the attempt after PAY proves it was never submitted or the session expired without a charge. */
    void expire(UUID checkoutId, UUID paymentReference);

    record PaymentTarget(UUID checkoutId, UUID paymentReference, long amountMinor, String currency, Instant payBy) {}

    record VerifiedCapture(UUID checkoutId, UUID paymentReference, String chargeReference, long amountMinor,
                           String currency, Instant capturedAt) {
        public VerifiedCapture {
            Objects.requireNonNull(checkoutId);
            Objects.requireNonNull(paymentReference);
            Objects.requireNonNull(capturedAt);
            if (chargeReference == null || chargeReference.isBlank() || chargeReference.length() > 200
                    || amountMinor < 0 || currency == null || !currency.matches("[A-Z]{3}")) {
                throw new IllegalArgumentException("Invalid verified capture evidence");
            }
        }
    }

    record Confirmation(Long orderId, boolean refundPending) {}
}
