package com.deliverysl.luxurydelivery.catalog.dto;

import java.math.BigDecimal;
import java.util.List;

public record CustomerRestaurant(
        Long id, String name, String description, String location, String cuisine, String image,
        double rating, boolean open, BigDecimal deliveryFee, Integer leadMinutes, List<MenuItem> menu
) {
    public record MenuItem(
            Long id, String name, String description, String category, String image,
            BigDecimal price, List<String> allergens
    ) {}
}
