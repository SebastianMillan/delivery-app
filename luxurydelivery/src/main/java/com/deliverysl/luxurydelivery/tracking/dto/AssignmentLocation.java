package com.deliverysl.luxurydelivery.tracking.dto;

import java.time.Instant;
import java.util.UUID;

public record AssignmentLocation(UUID assignmentId, Status status, Sample position, Long ageSeconds) {
    public enum Status { CURRENT, LAST_KNOWN, UNAVAILABLE }

    public record Sample(double latitude, double longitude, double accuracyMeters, long sequence, Instant sampledAt) {
        // Do not surface coordinates in incidental diagnostic output.
        @Override
        public String toString() {
            return "LocationSample[sequence=" + sequence + "]";
        }
    }
}
