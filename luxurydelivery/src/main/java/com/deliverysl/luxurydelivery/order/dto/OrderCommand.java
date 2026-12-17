package com.deliverysl.luxurydelivery.order.dto;

import com.deliverysl.luxurydelivery.order.model.OrderAction;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.util.UUID;

public record OrderCommand(
        @NotNull UUID requestId,
        @NotNull @PositiveOrZero Long expectedVersion,
        @NotNull OrderAction action,
        @Positive Long riderId,
        @Size(max = 300) String reason,
        @Positive @Max(180) Integer delayMinutes
) {}
