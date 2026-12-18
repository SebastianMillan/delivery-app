package com.deliverysl.luxurydelivery.dispatch.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

public record EligibleRider(String riderId) {
    @Schema(name = "EligibleRiderPage")
    public record Page(List<EligibleRider> items, int page, int size, boolean hasNext) {}
}
