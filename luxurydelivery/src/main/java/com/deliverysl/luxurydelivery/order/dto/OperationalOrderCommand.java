package com.deliverysl.luxurydelivery.order.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import tools.jackson.databind.JsonNode;

import java.util.UUID;

public record OperationalOrderCommand(
        @NotNull UUID requestId,
        @NotNull @Schema(type = "integer", minimum = "0", maximum = "9007199254740991") JsonNode expectedVersion,
        @NotNull @Pattern(regexp = "ACCEPT|REJECT|MARK_READY|CANCEL|DELAY") String action,
        @Size(max = 500) String reason,
        Integer delayMinutes) {

    @JsonAnySetter
    void rejectUnknown(String field, Object value) {
        throw new IllegalArgumentException("Only order command fields are allowed");
    }
}
