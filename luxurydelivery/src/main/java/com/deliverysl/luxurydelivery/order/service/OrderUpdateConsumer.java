package com.deliverysl.luxurydelivery.order.service;

import com.deliverysl.luxurydelivery.events.OrderEvent;
import com.deliverysl.luxurydelivery.events.OrderEventInbox;
import com.deliverysl.luxurydelivery.order.repository.OrderUpdateCursorRepository;
import lombok.RequiredArgsConstructor;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.context.annotation.Profile;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import java.util.Set;

@Component
@Profile("postgres & events & order-updates")
@RequiredArgsConstructor
public class OrderUpdateConsumer {
    public static final String GROUP = "operations-order-updates-v1";
    private static final Set<String> INVALIDATIONS =
            Set.of("order.created", "order.state-changed", "dispatch.assignment-accepted");

    private final OrderEventInbox inbox;
    private final OrderUpdateCursorRepository cursors;

    @KafkaListener(topics = OrderEvent.TOPIC, groupId = GROUP, containerFactory = "orderEventListenerFactory")
    public void receive(ConsumerRecord<String, String> record) {
        inbox.receive(GROUP, record, this::project);
    }

    public void project(OrderEvent event) {
        if (!INVALIDATIONS.contains(event.eventType())) {
            return;
        }
        long orderId;
        try {
            orderId = Long.parseLong(event.aggregateId());
        } catch (NumberFormatException ignored) {
            // The envelope can contain a decimal ID larger than PostgreSQL bigint.
            return;
        }
        cursors.advance(orderId);
    }
}
