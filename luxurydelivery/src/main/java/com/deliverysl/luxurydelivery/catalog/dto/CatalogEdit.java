package com.deliverysl.luxurydelivery.catalog.dto;

import com.deliverysl.luxurydelivery.product.model.DrinkSize;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Builder;

import java.math.BigDecimal;

@Builder
public record CatalogEdit(
        @NotBlank @Size(max = 255) String name,
        @Size(max = 255) String description,
        @Size(max = 255) String image,
        @DecimalMin("0") @Digits(integer = 36, fraction = 2) BigDecimal price,
        @Min(0) Integer calories,
        DrinkSize drinkSize,
        Boolean alcoholic,
        @DecimalMin("0") @DecimalMax("5") Double rating,
        @Size(max = 255) String location,
        @Size(max = 255) String phone
) {}
