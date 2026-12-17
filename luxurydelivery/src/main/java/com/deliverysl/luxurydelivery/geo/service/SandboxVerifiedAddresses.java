package com.deliverysl.luxurydelivery.geo.service;

import com.deliverysl.luxurydelivery.geo.repository.VerifiedAddressRepository;
import com.fasterxml.jackson.annotation.JsonCreator;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
@Profile("postgres & geo-sandbox")
@RequiredArgsConstructor
public class SandboxVerifiedAddresses implements VerifiedAddressResolver {

    private final VerifiedAddressRepository addresses;

    public enum Fixture {
        INSIDE, EDGE, OUTSIDE, AMBIGUOUS, NO_ROUTE, PROVIDER_UNAVAILABLE;

        @JsonCreator
        public static Fixture fromName(String name) {
            return Fixture.valueOf(name);
        }
    }

    public sealed interface Verification permits Verified, Ambiguous, Unavailable {}

    public record Verified(VerifiedAddress address, int minimumMinutes, int maximumMinutes) implements Verification {}

    public record Choice(String fixture, String street) {}

    public record Ambiguous(List<Choice> candidates) implements Verification {}

    public enum Unavailable implements Verification { GEOCODER_UNAVAILABLE, ROUTE_UNAVAILABLE }

    public Verification verify(Fixture fixture, long customerId) {
        var candidates = SandboxGeography.candidates(fixture);
        if (candidates.isEmpty()) {
            return Unavailable.GEOCODER_UNAVAILABLE;
        }
        if (candidates.size() > 1) {
            return new Ambiguous(candidates.stream().map(candidate ->
                    new Choice(candidate.name(), SandboxGeography.geocode(candidate).street())).toList());
        }
        var candidate = SandboxGeography.geocode(fixture);
        var route = SandboxGeography.routeTo(fixture);
        if (route.isEmpty()) {
            return Unavailable.ROUTE_UNAVAILABLE;
        }
        var address = new VerifiedAddress(UUID.randomUUID(), candidate.street(), "Ciudad de Prueba", "00000",
                "Acceso ficticio por el portal principal.", candidate.point());
        addresses.insert(customerId, address);
        return new Verified(address, route.get().minimumMinutes(), route.get().maximumMinutes());
    }

    @Override
    public Optional<VerifiedAddress> resolve(UUID addressId, long customerId) {
        return addresses.findOwned(addressId, customerId);
    }
}
