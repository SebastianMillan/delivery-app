package com.deliverysl.luxurydelivery.order.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.util.List;

public record OrderCart(
        @NotNull @Positive Long restaurantId,
        @NotEmpty @Size(max = 30) List<@NotNull @Valid Item> items,
        @NotNull @Valid Address deliveryAddress,
        @Size(max = 300) String preparationNote
) {
    public record Item(@NotNull @Positive Long productId, @NotNull @Positive @Max(25) Integer quantity) {}

    public record Address(
            @NotBlank @Size(max = 160) String street,
            @NotBlank @Size(max = 80) String city,
            @NotBlank @Pattern(regexp = "[0-9]{5}") String postalCode,
            @Size(max = 300) String instructions
    ) {}
}
