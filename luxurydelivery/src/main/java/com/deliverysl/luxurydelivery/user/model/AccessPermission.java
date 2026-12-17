package com.deliverysl.luxurydelivery.user.model;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public enum AccessPermission {
    PLATFORM_ADMIN("platform:admin"),
    CATALOG_ADMIN("catalog:admin"),
    STAFF_ADMIN("staff:admin"),
    ORDERS_READ("orders:read"),
    ORDERS_KITCHEN("orders:kitchen"),
    DISPATCH_WRITE("dispatch:write"),
    DELIVERY_OVERRIDE("delivery:override"),
    REFUNDS_REQUEST("refunds:request"),
    RIDER_OPERATE("rider:operate"),
    CHECKOUT_WRITE("checkout:write"),
    ORDERS_CANCEL("orders:cancel"),
    DELIVERY_PIN_READ("delivery-pin:read");

    private final String code;
}
