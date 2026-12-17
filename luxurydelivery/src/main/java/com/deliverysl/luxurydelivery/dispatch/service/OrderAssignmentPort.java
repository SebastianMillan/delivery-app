package com.deliverysl.luxurydelivery.dispatch.service;

import java.util.UUID;

public interface OrderAssignmentPort {
    void accept(AcceptOffer command);

    record AcceptOffer(long orderId, long restaurantId, long riderId, UUID offerId, UUID assignmentId,
                       UUID requestId, long expectedOfferVersion, long expectedOrderVersion) {}
}
