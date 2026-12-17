package com.deliverysl.luxurydelivery.catalog.model;

import com.deliverysl.luxurydelivery.product.model.MenuStatus;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.UUID;

@Entity
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class CatalogAudit {
    public enum Action {
        CREATED_PRODUCT, CHANGED_MENU_STATUS, CREATED_RESTAURANT, DEACTIVATED_RESTAURANT
    }

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;
    @Column(nullable = false)
    private Long actorId;
    @Column(nullable = false)
    private Long restaurantId;
    private Long productId;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private Action action;
    @Enumerated(EnumType.STRING)
    @Column(length = 16)
    private MenuStatus previousStatus;
    @Enumerated(EnumType.STRING)
    @Column(length = 16)
    private MenuStatus newStatus;
    @Column(nullable = false)
    private Instant occurredAt;

    public CatalogAudit(Action action, Long actorId, Long restaurantId, Long productId,
                        MenuStatus previousStatus, MenuStatus newStatus) {
        this.action = action;
        this.actorId = actorId;
        this.restaurantId = restaurantId;
        this.productId = productId;
        this.previousStatus = previousStatus;
        this.newStatus = newStatus;
        this.occurredAt = Instant.now();
    }
}
