package com.deliverysl.luxurydelivery.order.service;

import com.deliverysl.luxurydelivery.order.model.CheckoutAttempt;
import com.deliverysl.luxurydelivery.order.model.Order;
import com.deliverysl.luxurydelivery.order.model.OrderAction;
import com.deliverysl.luxurydelivery.order.model.OrderEvent;
import com.deliverysl.luxurydelivery.order.model.PaymentStatus;
import com.deliverysl.luxurydelivery.order.model.StateOrder;
import com.deliverysl.luxurydelivery.order.repository.CheckoutAttemptRepository;
import com.deliverysl.luxurydelivery.order.repository.OrderRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.InstantSource;
import java.util.Objects;

import static com.deliverysl.luxurydelivery.order.model.CheckoutAttempt.RefundStatus.*;

@Service
@Profile("postgres")
@RequiredArgsConstructor
class CheckoutRefundService implements CheckoutRefundPort {
    private final CheckoutAttemptRepository attempts;
    private final OrderRepository orders;
    private final InstantSource checkoutTime;

    @Override
    @Transactional
    public void apply(VerifiedRefund refund) {
        require(refund.status() == REFUNDED || refund.status() == REFUND_FAILED);
        // Same lock order as kitchen expiry: an existing order before its checkout.
        Order order = refund.orderId() == null ? null : orders.findForUpdate(refund.orderId()).orElseThrow();
        CheckoutAttempt attempt = attempts.findForRefundUpdate(refund.checkoutId()).orElseThrow();
        var capture = attempt.getCapture();
        require(refund.paymentReference().equals(attempt.getPaymentReference())
                && Objects.equals(refund.orderId(), attempt.getOrderId())
                && capture != null && refund.chargeReference().equals(capture.chargeReference())
                && Objects.equals(refund.amountMinor(), capture.capturedAmountMinor())
                && refund.currency().equals(capture.capturedCurrency()));
        require(order == null ? attempt.getStatus() == CheckoutAttempt.Status.CLOSED_UNFULFILLED
                : attempt.getStatus() == CheckoutAttempt.Status.COMPLETED
                  && refund.checkoutId().equals(order.getCheckoutId()) && order.isVerifiedPayment()
                  && order.getStateOrder() == StateOrder.CANCELLED);

        if (attempt.getRefundStatus() == refund.status()) {
            return;
        }
        require(attempt.getRefundStatus() == REFUND_PENDING
                && (order == null || order.getPaymentStatus() == PaymentStatus.REFUND_PENDING));
        attempt.applyRefund(refund.status());
        if (order != null && refund.status() == REFUNDED) {
            order.setPaymentStatus(PaymentStatus.REFUNDED);
            order.addEvent(OrderEvent.builder().action(OrderAction.CONFIRM_REFUND)
                    .stateAfter(order.getStateOrder()).paymentAfter(PaymentStatus.REFUNDED)
                    .requestId(refund.checkoutId()).occurredAt(checkoutTime.instant())
                    .reason("Stripe confirmó el reembolso total de prueba.").build());
        }
    }

    private static void require(boolean valid) {
        if (!valid) {
            throw new IllegalStateException("Refund evidence does not match the order and checkout");
        }
    }
}
