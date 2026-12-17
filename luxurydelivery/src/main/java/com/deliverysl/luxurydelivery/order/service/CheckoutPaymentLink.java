package com.deliverysl.luxurydelivery.order.service;

import java.util.Optional;
import java.util.UUID;

/** Optional PAY integration. These operations only access the local database. */
public interface CheckoutPaymentLink {
    void enqueue(UUID checkoutId);

    Optional<String> findUrl(UUID checkoutId);
}
