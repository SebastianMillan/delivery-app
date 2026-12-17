package com.deliverysl.luxurydelivery.order.service;

import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@EnableScheduling
@Profile("postgres & order-deadlines")
@RequiredArgsConstructor
public class OrderDeadlineWorker {
    private final OrderService orders;

    @Scheduled(fixedDelayString = "${app.orders.deadlines.poll-delay-ms:1000}")
    void expire() {
        orders.expireDueOrders();
    }
}
