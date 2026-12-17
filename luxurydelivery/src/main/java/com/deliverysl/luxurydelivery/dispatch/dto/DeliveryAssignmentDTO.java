package com.deliverysl.luxurydelivery.dispatch.dto;

import com.deliverysl.luxurydelivery.order.model.StateOrder;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record DeliveryAssignmentDTO(UUID assignmentId, String orderId, String riderId, String restaurantId,
                                    Status status, StateOrder orderState, int version, List<Action> availableActions,
                                    AddressView pickupAddress, AddressView deliveryAddress) {
    public enum Status { ACTIVE, COMPLETED }
    public enum Action { PICK_UP, DELIVER, FAIL_DELIVERY, UNASSIGN, CONFIRM_DELIVERY_EXCEPTION }

    public record AddressView(String line, String locality, String postalCode) {}

    public record DeliveryPin(String pin, Instant expiresAt) {
        @Override
        public String toString() {
            return "DeliveryPin[redacted]";
        }
    }

    public record Command(@NotNull UUID requestId,
                          @NotNull @Schema(type = "integer", minimum = "0", maximum = "9007199254740991") JsonNode expectedVersion,
                          @NotNull Action action,
                          @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
                          @Schema(type = "string", pattern = "^[0-9]{6}$") JsonNode pin, String reason, UUID caseId) {
        @JsonAnySetter
        void rejectUnknownField(String field, Object value) {
            throw new IllegalArgumentException("Campo de asignación no admitido.");
        }

        @Override
        public String toString() {
            return "AssignmentCommand[action=" + action + ", requestId=" + requestId + "]";
        }
    }
}
