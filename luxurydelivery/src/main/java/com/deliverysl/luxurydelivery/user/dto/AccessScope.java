package com.deliverysl.luxurydelivery.user.dto;

import com.deliverysl.luxurydelivery.user.model.AccessPermission;
import com.deliverysl.luxurydelivery.user.model.AccessRole;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

public record AccessScope(Long userId, Set<AccessRole> globalRoles, List<Membership> memberships) {

    public AccessScope {
        globalRoles = Set.copyOf(globalRoles);
        memberships = List.copyOf(memberships);
    }

    public Set<AccessPermission> permissions() {
        return permissionsOf(globalRoles);
    }

    public boolean permitsAt(Long restaurantId, AccessPermission permission) {
        return memberships.stream().anyMatch(membership -> membership.restaurantId().equals(restaurantId)
                && membership.permissions().contains(permission));
    }

    public record Membership(Long restaurantId, Set<AccessRole> roles) {
        public Membership {
            roles = Set.copyOf(roles);
        }

        public Set<AccessPermission> permissions() {
            return permissionsOf(roles);
        }
    }

    private static Set<AccessPermission> permissionsOf(Set<AccessRole> roles) {
        return roles.stream().flatMap(role -> role.permissions().stream()).collect(Collectors.toUnmodifiableSet());
    }
}
