package com.deliverysl.luxurydelivery.coverage.service;

import com.deliverysl.luxurydelivery.coverage.repository.CoverageRepository;
import com.deliverysl.luxurydelivery.coverage.service.DeliveryEligibility.Ineligible;
import com.deliverysl.luxurydelivery.coverage.service.DeliveryEligibility.Reason;
import com.deliverysl.luxurydelivery.coverage.service.DeliveryEligibility.Result;
import com.deliverysl.luxurydelivery.utils.DefaultsIds;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;

@Service
@Profile("postgres")
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class VerifiedDeliveryCoverage {

    private final CoverageRepository repository;
    private final DeliveryEligibility eligibility;

    /** Internal input. The caller must resolve it from a verified address owned by the authenticated customer. */
    public record VerifiedPoint(double longitude, double latitude) {
        public VerifiedPoint {
            if (!Double.isFinite(longitude) || longitude < -180 || longitude > 180
                    || !Double.isFinite(latitude) || latitude < -90 || latitude > 90) {
                throw new IllegalArgumentException("Invalid WGS84 point");
            }
        }
    }

    public Result check(long restaurantId, VerifiedPoint point, Instant now) {
        return evaluate(restaurantId, point, now, Optional.empty());
    }

    public Result checkForQuote(long restaurantId, VerifiedPoint point, Instant now, BigDecimal subtotal) {
        return evaluate(restaurantId, point, now, Optional.of(subtotal));
    }

    private Result evaluate(long restaurantId, VerifiedPoint point, Instant now, Optional<BigDecimal> subtotal) {
        if (restaurantId == DefaultsIds.DEFAULT_RESTAURANT_ID) {
            return new Ineligible(Reason.CLOSED);
        }
        var configuredPolicy = repository.findPolicy(restaurantId, point.longitude(), point.latitude(), now);
        if (configuredPolicy.isEmpty()) {
            return new Ineligible(Reason.CLOSED);
        }
        var policy = configuredPolicy.get();
        var local = now.atZone(policy.timeZone());
        boolean open = !policy.closedExceptionally()
                && policy.openings().stream().anyMatch(opening -> opening.contains(local));
        return eligibility.evaluate(policy.paused(), open, policy.tariff(), now, subtotal);
    }
}
