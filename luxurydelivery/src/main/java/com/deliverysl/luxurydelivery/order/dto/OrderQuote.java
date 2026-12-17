package com.deliverysl.luxurydelivery.order.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

public record OrderQuote(
        String quoteKey,
        List<Item> items,
        BigDecimal subtotal,
        BigDecimal deliveryFee,
        BigDecimal total,
        String currency,
        Instant estimatedFrom,
        Instant estimatedUntil
) {
    public record Item(Long productId, String name, int quantity, BigDecimal unitPrice,
                       BigDecimal subtotal, List<String> allergens) {}
}
