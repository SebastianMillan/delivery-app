package com.deliverysl.luxurydelivery.payment;

import com.deliverysl.luxurydelivery.order.exception.OrderWorkflowException;
import com.deliverysl.luxurydelivery.order.service.CheckoutPaymentLink;
import com.deliverysl.luxurydelivery.order.service.CheckoutPaymentPort;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.InstantSource;
import java.util.Optional;
import java.util.UUID;

class StripePaymentLink implements CheckoutPaymentLink {
    private final StripePaymentStore store;
    private final String account;
    private final CheckoutPaymentPort orders;
    private final InstantSource time;

    StripePaymentLink(StripePaymentStore store, String account, CheckoutPaymentPort orders, InstantSource time) {
        this.store = store;
        this.account = account;
        this.orders = orders;
        this.time = time;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void enqueue(UUID checkoutId) {
        if (store.exists(checkoutId)) {
            return;
        }
        var target = orders.prepare(checkoutId);
        if (target.amountMinor() <= 0 || !"EUR".equals(target.currency())) {
            throw new OrderWorkflowException(HttpStatus.UNPROCESSABLE_CONTENT, "checkout.stripe-unsupported-total",
                    "Checkout de prueba requiere un total positivo en EUR.");
        }
        store.enqueue(target, account);
    }

    @Override
    public Optional<String> findUrl(UUID checkoutId) {
        return store.findUrl(checkoutId, account, time.instant());
    }
}
