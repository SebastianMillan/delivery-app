package com.deliverysl.luxurydelivery.user.model;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.util.UUID;

@Entity
@Table(uniqueConstraints = @UniqueConstraint(columnNames = {"user_id", "restaurant_id", "role"}))
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class RestaurantMembership {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(nullable = false)
    private Long userId;

    @Column(nullable = false)
    private Long restaurantId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private AccessRole role;

    public RestaurantMembership(Long userId, Long restaurantId, AccessRole role) {
        this.userId = userId;
        this.restaurantId = restaurantId;
        this.role = role;
    }
}
