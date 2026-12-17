package com.deliverysl.luxurydelivery.order.model;

public enum StateOrder {
    PENDING,
    IN_KITCHEN,
    READY,
    ON_DELIVERY,
    DELIVERED,
    CANCELLED,
    NOT_DELIVERED;

    public boolean isClosed() {
        return this == DELIVERED || this == CANCELLED || this == NOT_DELIVERED;
    }
}
