package com.deliverysl.luxurydelivery.order.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalTime;

public record DeliverySettingsDTO(
        @NotNull Boolean acceptingOrders,
        @NotBlank @Pattern(regexp = "[0-9]{5}") String postalCode,
        @NotBlank @Size(max = 240) String pickupAddress,
        @NotNull LocalTime opensAt,
        @NotNull LocalTime closesAt,
        @NotNull @DecimalMin("0.00") @Digits(integer = 8, fraction = 2) BigDecimal fee,
        @NotNull @Positive @Max(180) Integer leadMinutes
) {}
