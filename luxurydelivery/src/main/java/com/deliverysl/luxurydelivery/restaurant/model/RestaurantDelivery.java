package com.deliverysl.luxurydelivery.restaurant.model;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalTime;
import java.time.ZoneId;

@Embeddable
@Getter
@NoArgsConstructor
@AllArgsConstructor
public class RestaurantDelivery {

    public static final ZoneId ZONE = ZoneId.of("Europe/Madrid");

    @Column(name = "delivery_accepting_orders")
    private Boolean acceptingOrders;
    @Column(name = "delivery_postal_code", length = 5)
    private String postalCode;
    @Column(name = "delivery_pickup_address", length = 240)
    private String pickupAddress;
    @Column(name = "delivery_opens_at")
    private LocalTime opensAt;
    @Column(name = "delivery_closes_at")
    private LocalTime closesAt;
    @Column(name = "delivery_fee", precision = 10, scale = 2)
    private BigDecimal fee;
    @Column(name = "delivery_lead_minutes")
    private Integer leadMinutes;

    public boolean isOpenAt(LocalTime time) {
        if (!Boolean.TRUE.equals(acceptingOrders) || opensAt == null || closesAt == null) {
            return false;
        }
        if (opensAt.equals(closesAt)) {
            return true;
        }
        if (opensAt.isBefore(closesAt)) {
            return !time.isBefore(opensAt) && time.isBefore(closesAt);
        }
        return !time.isBefore(opensAt) || time.isBefore(closesAt);
    }
}
