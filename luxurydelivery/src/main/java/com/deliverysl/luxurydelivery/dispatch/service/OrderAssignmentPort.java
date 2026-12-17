package com.deliverysl.luxurydelivery.dispatch.service;

import java.util.UUID;

public interface OrderAssignmentPort {
    // Called in the transaction that reserved the offer, with the rider identity and order already locked.
    void accept(AcceptOffer command);

    record AcceptOffer(long orderId, long restaurantId, long riderId, UUID offerId, UUID assignmentId,
                       UUID requestId, long expectedOfferVersion, long expectedOrderVersion) {}
}
