package com.deliverysl.luxurydelivery.orderline.dto;

import java.math.BigDecimal;
import java.util.List;

public record OrderlineDTO(
        Long id,
        String product,
        int quantity,
        BigDecimal subtotal,
        boolean active,
        Long productId,
        BigDecimal unitPrice,
        List<String> allergens
) {
}
