package com.deliverysl.luxurydelivery.coverage.service;

import com.deliverysl.luxurydelivery.coverage.model.DeliveryTariff;
import com.deliverysl.luxurydelivery.restaurant.model.Restaurant;
import com.deliverysl.luxurydelivery.restaurant.model.RestaurantDelivery;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;

@Service
public class DeliveryEligibility {

    public enum Reason { CLOSED, PAUSED, OUTSIDE_ZONE, BELOW_MINIMUM }

    public sealed interface Result permits Eligible, Ineligible {}

    public record Eligible(DeliveryTariff tariff, Instant estimatedFrom, Instant estimatedUntil) implements Result {}

    public record Ineligible(Reason reason) implements Result {}

    public Result checkPostalCode(Restaurant restaurant, String postalCode, Instant now) {
        var delivery = restaurant.getDelivery();
        if (!restaurant.isActive() || delivery == null) {
            return new Ineligible(Reason.CLOSED);
        }
        boolean paused = Boolean.FALSE.equals(delivery.getAcceptingOrders());
        boolean open = delivery.isOpenAt(now.atZone(RestaurantDelivery.ZONE).toLocalTime())
                && delivery.getFee() != null && delivery.getLeadMinutes() != null;
        DeliveryTariff tariff = open && postalCode != null && postalCode.equals(delivery.getPostalCode())
                ? new DeliveryTariff(delivery.getFee(), BigDecimal.ZERO, delivery.getLeadMinutes())
                : null;
        return evaluate(paused, open, Optional.ofNullable(tariff), now, Optional.empty());
    }

    Result evaluate(boolean paused, boolean open, Optional<DeliveryTariff> tariff, Instant now,
                    Optional<BigDecimal> subtotal) {
        if (paused) {
            return new Ineligible(Reason.PAUSED);
        }
        if (!open) {
            return new Ineligible(Reason.CLOSED);
        }
        if (tariff.isEmpty()) {
            return new Ineligible(Reason.OUTSIDE_ZONE);
        }
        DeliveryTariff selected = tariff.get();
        if (subtotal.isPresent() && subtotal.get().compareTo(selected.minimumSubtotal()) < 0) {
            return new Ineligible(Reason.BELOW_MINIMUM);
        }
        Instant estimatedFrom = now.plus(selected.leadMinutes(), ChronoUnit.MINUTES);
        // shortcut: fixed delivery window until preparation and route estimates are available.
        return new Eligible(selected, estimatedFrom, estimatedFrom.plus(15, ChronoUnit.MINUTES));
    }
}
