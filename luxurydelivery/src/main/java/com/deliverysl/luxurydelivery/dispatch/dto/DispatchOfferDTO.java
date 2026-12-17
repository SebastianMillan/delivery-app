package com.deliverysl.luxurydelivery.dispatch.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record DispatchOfferDTO(UUID offerId, String orderId, String riderId, String restaurantId,
                               Instant expiresAt, Status status, long version,
                               @JsonInclude(JsonInclude.Include.NON_NULL) UUID assignmentId) {
    public enum Status { PENDING, ACCEPTED, DECLINED, EXPIRED, INVALIDATED }
    public enum Action { ACCEPT, DECLINE }

    public record Page(List<DispatchOfferDTO> items, int page, int size, boolean hasNext) {}

    public record Availability(@NotNull Boolean available) {
        @JsonAnySetter
        public void rejectUnknownField(String field, Object value) {
            throw new IllegalArgumentException("Campo de disponibilidad no admitido.");
        }
    }

    public record Issue(@NotNull UUID requestId, @NotNull @PositiveOrZero @Max(9007199254740991L) Long expectedVersion,
                        @NotNull @Pattern(regexp = "[1-9][0-9]{0,18}") String riderId) {
        @JsonAnySetter
        public void rejectUnknownField(String field, Object value) {
            throw new IllegalArgumentException("Campo de oferta no admitido.");
        }
    }

    public record Response(@NotNull UUID requestId, @NotNull @PositiveOrZero @Max(9007199254740991L) Long expectedVersion,
                           @NotNull Action action) {
        @JsonAnySetter
        public void rejectUnknownField(String field, Object value) {
            throw new IllegalArgumentException("Campo de respuesta no admitido.");
        }
    }
}
