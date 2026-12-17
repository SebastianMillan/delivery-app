package com.deliverysl.luxurydelivery.user.model;

import java.util.Set;

import static com.deliverysl.luxurydelivery.user.model.AccessPermission.*;

public enum AccessRole {
    PLATFORM_ADMIN(false, AccessPermission.PLATFORM_ADMIN),
    CLIENT(false, CHECKOUT_WRITE, ORDERS_READ, ORDERS_CANCEL, DELIVERY_PIN_READ),
    RIDER(false, ORDERS_READ, RIDER_OPERATE),
    RESTAURANT_ADMIN(true, CATALOG_ADMIN, STAFF_ADMIN, ORDERS_READ),
    KITCHEN(true, ORDERS_READ, ORDERS_KITCHEN),
    DISPATCHER(true, ORDERS_READ, DISPATCH_WRITE),
    SUPPORT(true, ORDERS_READ, DELIVERY_OVERRIDE, REFUNDS_REQUEST);

    private final boolean restaurantRole;
    private final Set<AccessPermission> permissions;

    AccessRole(boolean restaurantRole, AccessPermission... permissions) {
        this.restaurantRole = restaurantRole;
        this.permissions = Set.of(permissions);
    }

    public boolean isRestaurantRole() {
        return restaurantRole;
    }

    public Set<AccessPermission> permissions() {
        return permissions;
    }
}
