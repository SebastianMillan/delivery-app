package com.deliverysl.luxurydelivery.order.model;

import com.deliverysl.luxurydelivery.user.model.UserRole;
import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(uniqueConstraints = @UniqueConstraint(columnNames = {"order_id", "actor_id", "request_id"}))
@Getter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OrderEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Setter
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "order_id", nullable = false)
    private Order order;

    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    private OrderAction action;
    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    private StateOrder stateAfter;
    @Enumerated(EnumType.STRING)
    private PaymentStatus paymentAfter;
    @Column(nullable = false)
    private Instant occurredAt;
    @Enumerated(EnumType.STRING)
    private UserRole actorRole;
    private Long actorId;
    private Long riderId;
    private UUID requestId;
    private Long expectedVersion;
    private Integer delayMinutes;
    @Column(length = 300)
    private String reason;
}
