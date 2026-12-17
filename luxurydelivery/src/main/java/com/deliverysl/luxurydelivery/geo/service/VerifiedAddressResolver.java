package com.deliverysl.luxurydelivery.geo.service;

import com.deliverysl.luxurydelivery.coverage.service.VerifiedDeliveryCoverage.VerifiedPoint;

import java.util.Optional;
import java.util.UUID;

public interface VerifiedAddressResolver {

    /**
     * Resolves a verified address belonging to the authenticated customer.
     * Unknown and foreign IDs both return empty. The customer ID must come from the session.
     */
    Optional<VerifiedAddress> resolve(UUID addressId, long customerId);

    /** Immutable delivery details that a caller can freeze in its own snapshot. */
    record VerifiedAddress(
            UUID addressId,
            String street,
            String city,
            String postalCode,
            String instructions,
            VerifiedPoint point
    ) {}
}
