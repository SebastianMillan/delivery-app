package com.deliverysl.luxurydelivery.order.model;

import com.deliverysl.luxurydelivery.geo.service.VerifiedAddressResolver.VerifiedAddress;
import com.deliverysl.luxurydelivery.order.dto.CheckoutDTO.Totals;
import com.deliverysl.luxurydelivery.order.dto.CheckoutDTO.Window;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class CheckoutQuote {
    @Id
    private UUID id;
    @Column(nullable = false, updatable = false)
    private Long clientId;
    @Column(nullable = false, updatable = false)
    private UUID cartRevision;
    @Column(nullable = false, updatable = false)
    private Long restaurantId;
    @Column(nullable = false, updatable = false)
    private Instant expiresAt;
    @Column(nullable = false, updatable = false)
    private Instant startsAt;
    @Column(nullable = false, updatable = false)
    private Instant endsAt;
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, updatable = false)
    private Snapshot snapshot;

    public CheckoutQuote(Long clientId, UUID cartRevision, Long restaurantId, Instant expiresAt,
                         Window window, Snapshot snapshot) {
        this.id = UUID.randomUUID();
        this.clientId = clientId;
        this.cartRevision = cartRevision;
        this.restaurantId = restaurantId;
        this.expiresAt = expiresAt;
        this.startsAt = window.startsAt();
        this.endsAt = window.endsAt();
        this.snapshot = snapshot;
    }

    public record Snapshot(VerifiedAddress address, String pickupAddress, List<Line> lines, Totals totals,
                           String zoneVersion, long minimumSubtotalMinor, int leadMinutes) {
        public Snapshot {
            lines = List.copyOf(lines);
        }
    }

    public record Line(Long productId, String name, String description, String variant, int quantity,
                       long unitPriceMinor, long subtotalMinor, List<String> allergens) {
        public Line {
            allergens = List.copyOf(allergens);
        }
    }
}
