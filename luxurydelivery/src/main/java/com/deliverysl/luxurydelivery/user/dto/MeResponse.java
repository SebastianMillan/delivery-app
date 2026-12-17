package com.deliverysl.luxurydelivery.user.dto;

import com.deliverysl.luxurydelivery.user.model.AccessPermission;

import java.util.List;
import java.util.Set;

public record MeResponse(String userId, List<String> globalRoles, List<String> permissions,
                         List<Membership> memberships) {

    public static MeResponse from(AccessScope scope) {
        return new MeResponse(scope.userId().toString(),
                scope.globalRoles().stream().map(Enum::name).sorted().toList(),
                permissionCodes(scope.permissions()),
                scope.memberships().stream().map(membership -> new Membership(membership.restaurantId().toString(),
                        membership.roles().stream().map(Enum::name).sorted().toList(),
                        permissionCodes(membership.permissions()))).toList());
    }

    public record Membership(String restaurantId, List<String> roles, List<String> permissions) {}

    private static List<String> permissionCodes(Set<AccessPermission> permissions) {
        return permissions.stream().map(AccessPermission::getCode).sorted().toList();
    }
}
