package com.deliverysl.luxurydelivery.notifications.repository;

import com.deliverysl.luxurydelivery.events.OrderEvent;
import com.deliverysl.luxurydelivery.notifications.dto.OrderNotice;
import com.deliverysl.luxurydelivery.order.model.StateOrder;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

@Repository
@Profile("postgres & notifications")
@RequiredArgsConstructor
public class OrderNoticeRepository {
    private final JdbcClient jdbc;

    public void insertForOwner(long orderId, OrderEvent event, String state) {
        jdbc.sql("""
                INSERT INTO customer_order_notice (client_id, event_id, order_id, state, occurred_at)
                SELECT o.client_id, :eventId, o.id, :state, :occurredAt
                FROM orders o WHERE o.id = :orderId AND o.client_id IS NOT NULL
                ON CONFLICT (client_id, event_id) DO NOTHING
                """).param("orderId", orderId).param("eventId", event.eventId()).param("state", state)
                .param("occurredAt", event.occurredAt().atOffset(ZoneOffset.UTC)).update();
    }

    public List<OrderNotice> listForOwner(long actorId, int page, int size) {
        return jdbc.sql("""
                SELECT n.event_id, n.order_id, n.state, n.occurred_at
                FROM customer_order_notice n
                JOIN orders o ON o.id = n.order_id AND o.client_id = n.client_id AND o.active
                WHERE n.client_id = :actorId
                ORDER BY n.occurred_at DESC, n.event_id DESC
                LIMIT :limit OFFSET :offset
                """).param("actorId", actorId).param("limit", size + 1).param("offset", (long) page * size)
                .query((rs, row) -> new OrderNotice(rs.getObject("event_id", UUID.class), rs.getString("order_id"),
                        StateOrder.valueOf(rs.getString("state")),
                        rs.getObject("occurred_at", OffsetDateTime.class).toInstant()))
                .list();
    }
}
