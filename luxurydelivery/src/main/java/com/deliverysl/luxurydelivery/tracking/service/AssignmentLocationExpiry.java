package com.deliverysl.luxurydelivery.tracking.service;

import com.deliverysl.luxurydelivery.tracking.repository.AssignmentLocationRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.InstantSource;

@Component
@Profile("postgres")
@EnableScheduling
@RequiredArgsConstructor
public class AssignmentLocationExpiry {
    private final AssignmentLocationRepository locations;
    private final InstantSource checkoutTime;

    @Scheduled(fixedDelay = 60_000)
    public void expire() {
        locations.forgetPositionsThrough(checkoutTime.instant().minus(AssignmentLocationService.RETENTION));
    }
}
