package com.deliverysl.luxurydelivery.order.dto;

import com.deliverysl.luxurydelivery.order.model.CheckoutAttempt.RefundStatus;
import com.deliverysl.luxurydelivery.order.model.CheckoutAttempt.Status;
import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.NotNull;

import java.time.Instant;
import java.util.UUID;

public final class CheckoutDTO {
    private CheckoutDTO() {}

    public record QuoteRequest(@NotNull UUID cartRevision, @NotNull UUID addressId) {}

    public record CheckoutRequest(@NotNull UUID quoteId, @NotNull UUID cartRevision) {}

    public record Totals(String currency, long subtotalMinor, long deliveryFeeMinor, long taxIncludedMinor,
                         long totalMinor) {}

    public record Window(Instant startsAt, Instant endsAt) {}

    public record Quote(UUID quoteId, UUID cartRevision, String restaurantId, Instant expiresAt, Totals totals,
                        Window window) {}

    public record Checkout(UUID checkoutId, Status status, String paymentStatus, RefundStatus refundStatus,
                           Instant payBy, String orderId,
                           @JsonInclude(JsonInclude.Include.NON_NULL) String paymentUrl) {}
}
