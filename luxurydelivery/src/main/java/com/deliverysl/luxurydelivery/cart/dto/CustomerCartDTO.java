package com.deliverysl.luxurydelivery.cart.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

public record CustomerCartDTO(UUID revision, Long restaurantId, String restaurantName, String postalCode,
                              List<Item> items, BigDecimal subtotal) {

    public static final int MAX_PRODUCTS = 30;
    public static final int MAX_QUANTITY = 25;

    public static final CustomerCartDTO EMPTY = new CustomerCartDTO(null, null, null, null, List.of(), BigDecimal.ZERO);

    public record Item(Long productId, String name, int quantity, BigDecimal unitPrice,
                       BigDecimal subtotal, boolean available) {}

    public record AddItem(@NotNull @Positive Long restaurantId, @NotNull @Positive Long productId) {}

    public record ChangeQuantity(@NotNull UUID revision, @NotNull @Min(0) @Max(MAX_QUANTITY) Integer quantity) {}
}
