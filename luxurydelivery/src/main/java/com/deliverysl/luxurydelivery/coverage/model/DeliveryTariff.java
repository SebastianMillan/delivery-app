package com.deliverysl.luxurydelivery.coverage.model;

import java.math.BigDecimal;

public record DeliveryTariff(BigDecimal fee, BigDecimal minimumSubtotal, int leadMinutes) {}
