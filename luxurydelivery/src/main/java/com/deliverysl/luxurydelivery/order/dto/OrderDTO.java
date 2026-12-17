package com.deliverysl.luxurydelivery.order.dto;

import com.deliverysl.luxurydelivery.order.model.OrderAction;
import com.deliverysl.luxurydelivery.order.model.PaymentStatus;
import com.deliverysl.luxurydelivery.order.model.StateOrder;
import com.deliverysl.luxurydelivery.orderline.dto.OrderlineDTO;
import com.deliverysl.luxurydelivery.user.model.UserRole;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

public record OrderDTO(
        Long id,
        StateOrder stateOrder,
        Instant dateTime,
        List<OrderlineDTO> orderlineDTOList,
        BigDecimal total,
        String nameEmploye,
        String nameClient,
        String nameRider,
        boolean active,
        long version,
        Long restaurantId,
        String restaurantName,
        String pickupAddress,
        Long riderId,
        boolean riderAssigned,
        Instant riderAcceptedAt,
        OrderCart.Address deliveryAddress,
        String preparationNote,
        BigDecimal subtotal,
        BigDecimal deliveryFee,
        String currency,
        PaymentStatus paymentStatus,
        Instant estimatedFrom,
        Instant estimatedUntil,
        Instant acceptBy,
        boolean acceptanceOverdue,
        boolean incidentOpen,
        String incidentReason,
        List<OrderAction> availableActions,
        List<Event> history
) {
    public record Event(OrderAction action, StateOrder stateOrder, PaymentStatus paymentStatus,
                        Instant occurredAt, UserRole actorRole, Long actorId, Long riderId,
                        String reason, Integer delayMinutes) {}

    public record Summary(Long id, StateOrder stateOrder, long version, Instant dateTime, Long restaurantId,
                          String restaurantName, boolean riderAssigned, Instant riderAcceptedAt, BigDecimal total,
                          String currency, PaymentStatus paymentStatus, Instant estimatedUntil,
                          Instant acceptBy, boolean acceptanceOverdue, boolean incidentOpen) {}

    public record DispatchRider(Long id, String name) {}
}
