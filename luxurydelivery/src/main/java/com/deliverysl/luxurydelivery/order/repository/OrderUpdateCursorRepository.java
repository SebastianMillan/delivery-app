package com.deliverysl.luxurydelivery.order.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Repository
@Profile("postgres & events & order-updates")
@RequiredArgsConstructor
public class OrderUpdateCursorRepository {
    private final JdbcClient jdbc;

    @Transactional(propagation = Propagation.MANDATORY)
    public void advance(long orderId) {
        // The upsert locks the site's single cursor row until the inbox transaction commits.
        jdbc.sql("""
                INSERT INTO order_update_cursor (restaurant_id, cursor_id)
                SELECT restaurant_id, :cursor FROM orders WHERE id = :order AND restaurant_id IS NOT NULL
                ON CONFLICT (restaurant_id) DO UPDATE SET cursor_id = EXCLUDED.cursor_id
                """).param("cursor", UUID.randomUUID()).param("order", orderId).update();
    }

    @Transactional(readOnly = true, timeout = 5)
    public String current(long restaurantId) {
        return jdbc.sql("SELECT cursor_id FROM order_update_cursor WHERE restaurant_id = :restaurant")
                .param("restaurant", restaurantId).query(UUID.class).optional().map(UUID::toString).orElse("");
    }
}
