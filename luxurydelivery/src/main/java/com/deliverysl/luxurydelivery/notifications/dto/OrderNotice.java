package com.deliverysl.luxurydelivery.notifications.dto;

import com.deliverysl.luxurydelivery.order.model.StateOrder;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record OrderNotice(UUID eventId, String orderId, StateOrder state, Instant occurredAt) {
    public record Page(List<OrderNotice> items, int page, int size, boolean hasNext) {}
}
