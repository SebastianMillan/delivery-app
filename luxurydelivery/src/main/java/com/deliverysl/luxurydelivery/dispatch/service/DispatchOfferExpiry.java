package com.deliverysl.luxurydelivery.dispatch.service;

import com.deliverysl.luxurydelivery.dispatch.repository.DispatchRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@Profile("postgres & dispatch")
@EnableScheduling
@RequiredArgsConstructor
public class DispatchOfferExpiry {
    private final DispatchRepository dispatch;

    @Scheduled(fixedDelayString = "${app.dispatch.expiry-delay-ms:5000}",
            initialDelayString = "${app.dispatch.expiry-delay-ms:5000}")
    public void expire() {
        dispatch.expireDue();
    }
}
