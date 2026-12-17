package com.deliverysl.luxurydelivery.order.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.RequiredArgsConstructor;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(uniqueConstraints = @UniqueConstraint(columnNames = {"client_id", "idempotency_key"}))
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class CheckoutAttempt {
    @Id
    private UUID id;
    @Column(nullable = false, updatable = false)
    private Long clientId;
    @Column(nullable = false, updatable = false)
    private UUID quoteId;
    @Column(nullable = false, updatable = false)
    private UUID cartRevision;
    @Column(nullable = false, updatable = false)
    private UUID idempotencyKey;
    @Column(nullable = false, updatable = false, length = 64)
    private String fingerprint;
    @Column(nullable = false, updatable = false)
    private Instant payBy;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    private Status status;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    private RefundStatus refundStatus;
    private Long orderId;

    public CheckoutAttempt(CheckoutQuote quote, UUID idempotencyKey, String fingerprint, Instant payBy) {
        this.id = UUID.randomUUID();
        this.clientId = quote.getClientId();
        this.quoteId = quote.getId();
        this.cartRevision = quote.getCartRevision();
        this.idempotencyKey = idempotencyKey;
        this.fingerprint = fingerprint;
        this.payBy = payBy;
        this.status = Status.PENDING_PAYMENT;
        this.refundStatus = RefundStatus.NONE;
    }

    public void expireWithoutProvider(Instant now) {
        if (status == Status.PENDING_PAYMENT && !now.isBefore(payBy)) {
            status = Status.EXPIRED;
        }
    }

    @Getter
    @RequiredArgsConstructor
    public enum Status {
        PENDING_PAYMENT("PENDING"), COMPLETED("CAPTURED"), EXPIRED("EXPIRED"), FAILED("FAILED"),
        CLOSED_UNFULFILLED("CAPTURED");

        private final String paymentStatus;
    }

    public enum RefundStatus { NONE, REFUND_PENDING, REFUNDED, REFUND_FAILED }
}
