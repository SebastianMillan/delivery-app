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
public class AccessAudit {
    public enum Action {
        GRANTED, REVOKED, MOVED, INVITED, INVITATION_ACCEPTED, INVITATION_REVOKED
    }

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Action action;

    @Column(nullable = false)
    private Long actorId;

    @Column(nullable = false)
    private Long userId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private AccessRole role;

    private Long fromRestaurantId;
    private Long toRestaurantId;
    private UUID invitationId;

    @Column(nullable = false)
    private Instant occurredAt;

    public AccessAudit(Action action, Long actorId, Long userId, AccessRole role,
                       Long fromRestaurantId, Long toRestaurantId, UUID invitationId, Instant occurredAt) {
        this.action = action;
        this.actorId = actorId;
        this.userId = userId;
        this.role = role;
        this.fromRestaurantId = fromRestaurantId;
        this.toRestaurantId = toRestaurantId;
        this.invitationId = invitationId;
        this.occurredAt = occurredAt;
    }
}
