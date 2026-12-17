package com.deliverysl.luxurydelivery.coverage.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import tools.jackson.core.JsonParser;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.annotation.JsonDeserialize;
import tools.jackson.databind.deser.std.StdScalarDeserializer;

import java.util.List;

public final class DeliveryPolicyManagement {
    private static final String LOCAL_TIME = "(?:[01][0-9]|2[0-3]):[0-5][0-9](?::[0-5][0-9](?:\\.[0-9]{1,6})?)?";
    private static final String TIMESTAMP =
            "[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(?:\\.[0-9]{1,6})?(?:Z|[+-][0-9]{2}:[0-9]{2})";

    private DeliveryPolicyManagement() {}

    public record Snapshot(String restaurantId, String revision,
                           @JsonInclude(JsonInclude.Include.ALWAYS) Policy policy) {}

    public record Replacement(@NotNull @Pattern(regexp = "[0-9a-f]{64}") String expectedRevision,
                              @NotNull @Valid Policy policy) {}

    public record Policy(@NotNull @Size(min = 1, max = 100) String timeZone,
                         @NotNull @JsonDeserialize(using = StrictBoolean.class) Boolean paused,
                         @NotNull @Size(max = 100) List<@NotNull @Valid Opening> openings,
                         @NotNull @Size(max = 100) List<@NotNull @Valid Closure> closures) {}

    public record Opening(@NotNull @Pattern(regexp = "MONDAY|TUESDAY|WEDNESDAY|THURSDAY|FRIDAY|SATURDAY|SUNDAY")
                          String day,
                          @NotNull @Pattern(regexp = LOCAL_TIME) String opensAt,
                          @NotNull @Pattern(regexp = LOCAL_TIME) String closesAt) {}

    public record Closure(@NotNull @Pattern(regexp = TIMESTAMP) String startsAt,
                          @NotNull @Pattern(regexp = TIMESTAMP) String endsAt) {}

    static final class StrictBoolean extends StdScalarDeserializer<Boolean> {
        StrictBoolean() {
            super(Boolean.class);
        }

        @Override
        public Boolean deserialize(JsonParser parser, DeserializationContext context) {
            return parser.getBooleanValue();
        }
    }
}
