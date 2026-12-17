package com.deliverysl.luxurydelivery.notifications.service;

import com.deliverysl.luxurydelivery.events.OrderEvent;
import com.deliverysl.luxurydelivery.notifications.dto.OrderNotice;
import com.deliverysl.luxurydelivery.notifications.repository.OrderNoticeRepository;
import com.deliverysl.luxurydelivery.user.model.AccessRole;
import com.deliverysl.luxurydelivery.user.service.AccessScopeService;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Profile("postgres & notifications")
@RequiredArgsConstructor
public class OrderNoticeService {
    private final OrderNoticeRepository notices;
    private final AccessScopeService access;

    @Transactional(readOnly = true)
    public OrderNotice.Page listMine(long actorId, int page, int size) {
        if (!access.resolve(actorId).globalRoles().contains(AccessRole.CLIENT)) {
            throw new AccessDeniedException("La bandeja de pedidos requiere una cuenta de cliente.");
        }
        var items = notices.listForOwner(actorId, page, size);
        return new OrderNotice.Page(items.subList(0, Math.min(items.size(), size)), page, size, items.size() > size);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void project(OrderEvent event) {
        if (!event.eventType().equals("order.created") && !event.eventType().equals("order.state-changed")) {
            return;
        }
        long orderId;
        try {
            orderId = Long.parseLong(event.aggregateId());
        } catch (NumberFormatException ignored) {
            // The event accepts 19 digits, but a value beyond bigint cannot identify a local order.
            return;
        }
        notices.insertForOwner(orderId, event, event.payload().path("state").stringValue());
    }
}
