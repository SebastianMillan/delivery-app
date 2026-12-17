package com.deliverysl.luxurydelivery.notifications.service;

import com.deliverysl.luxurydelivery.events.OrderEvent;
import com.deliverysl.luxurydelivery.events.OrderEventInbox;
import lombok.RequiredArgsConstructor;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.context.annotation.Profile;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
@Profile("postgres & events & notifications")
@RequiredArgsConstructor
public class OrderNoticeConsumer {
    public static final String GROUP = "customer-order-notices-v1";

    private final OrderEventInbox inbox;
    private final OrderNoticeService notices;

    @KafkaListener(topics = OrderEvent.TOPIC, groupId = GROUP, containerFactory = "orderEventListenerFactory")
    public void receive(ConsumerRecord<String, String> record) {
        inbox.receive(GROUP, record, notices::project);
    }
}
