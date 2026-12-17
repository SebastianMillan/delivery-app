package com.deliverysl.luxurydelivery.order.service;

import com.deliverysl.luxurydelivery.order.model.CheckoutAttempt.RefundStatus;

import java.util.UUID;

/** PAY verifies the provider refund against the captured payment before invoking this port. */
public interface CheckoutRefundPort {
    void apply(VerifiedRefund refund);

    record VerifiedRefund(UUID checkoutId, UUID paymentReference, Long orderId, String chargeReference,
                          long amountMinor, String currency, RefundStatus status) {}
}
