package com.deliverysl.luxurydelivery.order.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

import java.util.UUID;

public record CreateOrderDTO(
        @NotNull UUID requestId,
        @NotBlank @Pattern(regexp = "[0-9a-f]{64}") String quoteKey,
        @NotNull @Valid OrderCart cart
) {
}
