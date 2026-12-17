package com.deliverysl.luxurydelivery.user.model;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.UUID;

@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class AccessInvitation {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(nullable = false)
    private Long issuerId;

    @Column(nullable = false)
    private Long userId;

    private Long restaurantId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private AccessRole role;

    @Column(nullable = false, unique = true, length = 64)
    private String tokenDigest;

    @Column(nullable = false)
    private Instant expiresAt;

    private Instant acceptedAt;
    private Instant revokedAt;

    public AccessInvitation(Long issuerId, Long userId, Long restaurantId, AccessRole role, String tokenDigest,
                            Instant expiresAt) {
        this.issuerId = issuerId;
        this.userId = userId;
        this.restaurantId = restaurantId;
        this.role = role;
        this.tokenDigest = tokenDigest;
        this.expiresAt = expiresAt;
    }

    public boolean isPendingAt(Instant now) {
        return acceptedAt == null && revokedAt == null && expiresAt.isAfter(now);
    }

    public void accept(Instant now) {
        acceptedAt = now;
    }

    public void revoke(Instant now) {
        revokedAt = now;
    }
}
