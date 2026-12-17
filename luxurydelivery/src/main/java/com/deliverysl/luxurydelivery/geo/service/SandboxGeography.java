package com.deliverysl.luxurydelivery.geo.service;

import com.deliverysl.luxurydelivery.coverage.service.VerifiedDeliveryCoverage.VerifiedPoint;
import com.deliverysl.luxurydelivery.geo.service.SandboxVerifiedAddresses.Fixture;

import java.util.List;
import java.util.Optional;

final class SandboxGeography {

    record Candidate(String street, VerifiedPoint point) {}

    record RouteEstimate(int minimumMinutes, int maximumMinutes) {}

    static List<Fixture> candidates(Fixture fixture) {
        return switch (fixture) {
            case AMBIGUOUS -> List.of(Fixture.INSIDE, Fixture.EDGE);
            case PROVIDER_UNAVAILABLE -> List.of();
            default -> List.of(fixture);
        };
    }

    static Candidate geocode(Fixture fixture) {
        return switch (fixture) {
            case INSIDE -> new Candidate("Calle de Prueba 1", new VerifiedPoint(2, 1));
            case EDGE -> new Candidate("Calle de Prueba 2", new VerifiedPoint(0, 2));
            case OUTSIDE -> new Candidate("Calle de Prueba 3", new VerifiedPoint(-0.001, 2));
            case NO_ROUTE -> new Candidate("Calle de Prueba 4", new VerifiedPoint(1, 2));
            case AMBIGUOUS, PROVIDER_UNAVAILABLE -> throw new IllegalArgumentException("Unresolved fixture");
        };
    }

    static Optional<RouteEstimate> routeTo(Fixture fixture) {
        // shortcut: the mock has a fixed origin; use a site origin and a licensed provider before real service.
        return switch (fixture) {
            case INSIDE -> Optional.of(new RouteEstimate(8, 12));
            case EDGE -> Optional.of(new RouteEstimate(12, 18));
            case OUTSIDE -> Optional.of(new RouteEstimate(15, 22));
            case NO_ROUTE -> Optional.empty();
            case AMBIGUOUS, PROVIDER_UNAVAILABLE -> throw new IllegalArgumentException("Unresolved fixture");
        };
    }

    private SandboxGeography() {}
}
