package com.deliverysl.luxurydelivery.user.service;

import com.deliverysl.luxurydelivery.restaurant.repository.RestaurantRepository;
import com.deliverysl.luxurydelivery.user.dto.AccessScope;
import com.deliverysl.luxurydelivery.user.model.*;
import com.deliverysl.luxurydelivery.user.repository.*;
import com.deliverysl.luxurydelivery.utils.DefaultsIds;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.*;

import static com.deliverysl.luxurydelivery.user.model.AccessAudit.Action.*;
import static com.deliverysl.luxurydelivery.user.model.AccessRole.*;

@Service
@RequiredArgsConstructor
@Transactional
public class AccessScopeService {
    private static final Duration INVITATION_TTL = Duration.ofHours(48);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final UserRepository users;
    private final RestaurantRepository restaurants;
    private final RestaurantMembershipRepository memberships;
    private final GlobalRoleGrantRepository globalGrants;
    private final AccessInvitationRepository invitations;
    private final AccessAuditRepository audit;

    @Transactional(readOnly = true)
    public AccessScope resolve(Long userId) {
        User user = requireActiveAccount(userId);
        Map<Long, Set<AccessRole>> byRestaurant = new LinkedHashMap<>();
        for (RestaurantMembership membership : memberships.findActiveByUserId(userId)) {
            byRestaurant.computeIfAbsent(membership.getRestaurantId(), id -> EnumSet.noneOf(AccessRole.class))
                    .add(membership.getRole());
        }
        return new AccessScope(userId, globalRolesOf(user), byRestaurant.entrySet().stream()
                .map(entry -> new AccessScope.Membership(entry.getKey(), entry.getValue())).toList());
    }

    @Transactional(readOnly = true)
    public boolean permitsGlobally(Long userId, AccessPermission permission) {
        return activeAccount(userId).map(this::globalRolesOf).stream().flatMap(Set::stream)
                .anyMatch(role -> role.permissions().contains(permission));
    }

    public void grantMembership(Long actorId, Long userId, Long restaurantId, AccessRole role) {
        lockUsers(actorId, userId);
        requireRestaurantRole(restaurantId, role);
        requireManagement(actorId, userId, restaurantId, role);
        requireActiveAccount(userId);
        requireActiveRestaurant(restaurantId);
        grant(actorId, userId, restaurantId, role, null, Instant.now());
    }

    public void revokeMembership(Long actorId, Long userId, Long restaurantId, AccessRole role) {
        lockUsers(actorId, userId);
        requireRestaurantRole(restaurantId, role);
        requireManagement(actorId, userId, restaurantId, role);
        memberships.findByUserIdAndRestaurantIdAndRole(userId, restaurantId, role).ifPresent(membership -> {
            memberships.delete(membership);
            record(REVOKED, actorId, userId, role, restaurantId, null, null, Instant.now());
        });
    }

    public void moveMembership(Long actorId, Long userId, Long fromId, Long toId, AccessRole role) {
        lockUsers(actorId, userId);
        requireRestaurantRole(fromId, role);
        requireRestaurantRole(toId, role);
        requireManagement(actorId, userId, fromId, role);
        requireManagement(actorId, userId, toId, role);
        requireActiveRestaurant(toId);
        if (fromId.equals(toId)) {
            return;
        }
        memberships.findByUserIdAndRestaurantIdAndRole(userId, fromId, role).ifPresent(from -> {
            if (memberships.findByUserIdAndRestaurantIdAndRole(userId, toId, role).isEmpty()) {
                memberships.save(new RestaurantMembership(userId, toId, role));
            }
            memberships.delete(from);
            record(MOVED, actorId, userId, role, fromId, toId, null, Instant.now());
        });
    }

    public IssuedInvitation issueInvitation(Long actorId, Long userId, Long restaurantId, AccessRole role) {
        lockUsers(actorId, userId);
        requireManagement(actorId, userId, restaurantId, role);
        requireActiveAccount(userId);
        if (restaurantId != null) {
            requireActiveRestaurant(restaurantId);
        }

        byte[] random = new byte[32];
        RANDOM.nextBytes(random);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
        Instant now = Instant.now();
        AccessInvitation invitation = invitations.save(new AccessInvitation(actorId, userId, restaurantId, role,
                digest(token), now.plus(INVITATION_TTL)));
        record(INVITED, actorId, userId, role, null, restaurantId, invitation.getId(), now);
        return new IssuedInvitation(invitation.getId(), token, invitation.getExpiresAt());
    }

    public void acceptInvitation(Long userId, UUID invitationId, String token) {
        if (token == null || !token.matches("[A-Za-z0-9_-]{43}")) {
            throw invalidInvitation();
        }
        Long issuerId = invitations.findIssuer(invitationId, userId).orElseThrow(this::invalidInvitation);
        lockUsers(issuerId, userId);
        AccessInvitation invitation = invitations.findForUpdate(invitationId).orElseThrow(this::invalidInvitation);
        Instant now = Instant.now();
        if (!invitation.isPendingAt(now) || !MessageDigest.isEqual(
                invitation.getTokenDigest().getBytes(StandardCharsets.US_ASCII),
                digest(token).getBytes(StandardCharsets.US_ASCII))) {
            throw invalidInvitation();
        }
        requireActiveAccount(userId);
        Long restaurantId = invitation.getRestaurantId();
        AccessRole role = invitation.getRole();
        requireManagement(issuerId, userId, restaurantId, role);
        if (restaurantId != null) {
            requireActiveRestaurant(restaurantId);
        }
        grant(userId, userId, restaurantId, role, invitationId, now);
        invitation.accept(now);
        record(INVITATION_ACCEPTED, userId, userId, role, null, restaurantId, invitationId, now);
    }

    public void revokeInvitation(Long actorId, UUID invitationId) {
        lockUsers(actorId, actorId);
        AccessInvitation invitation = invitations.findForUpdate(invitationId).orElseThrow(this::invalidInvitation);
        Long userId = invitation.getUserId();
        Long restaurantId = invitation.getRestaurantId();
        AccessRole role = invitation.getRole();
        requireManagement(actorId, userId, restaurantId, role);

        Instant now = Instant.now();
        if (invitation.isPendingAt(now)) {
            invitation.revoke(now);
            record(INVITATION_REVOKED, actorId, userId, role, restaurantId, null, invitationId, now);
        }
    }

    public void revokeRider(Long actorId, Long userId) {
        lockUsers(actorId, userId);
        requireManagement(actorId, userId, null, RIDER);
        globalGrants.findByUserIdAndRole(userId, RIDER).ifPresent(grant -> {
            globalGrants.delete(grant);
            record(REVOKED, actorId, userId, RIDER, null, null, null, Instant.now());
        });
    }

    private void grant(Long actorId, Long userId, Long restaurantId, AccessRole role, UUID invitationId, Instant now) {
        if (restaurantId == null) {
            if (globalGrants.findByUserIdAndRole(userId, role).isPresent()) {
                return;
            }
            globalGrants.save(new GlobalRoleGrant(userId, role));
        } else {
            if (memberships.findByUserIdAndRestaurantIdAndRole(userId, restaurantId, role).isPresent()) {
                return;
            }
            memberships.save(new RestaurantMembership(userId, restaurantId, role));
        }
        record(GRANTED, actorId, userId, role, null, restaurantId, invitationId, now);
    }

    private void requireManagement(Long actorId, Long userId, Long restaurantId, AccessRole role) {
        if (actorId.equals(userId) || role == null || role == PLATFORM_ADMIN || role == CLIENT) {
            throw new AccessDeniedException("No puedes conceder ni administrar ese rol.");
        }
        if (role != RIDER || restaurantId != null) {
            requireRestaurantRole(restaurantId, role);
        }
        AccessScope scope = resolve(actorId);
        if (scope.globalRoles().contains(PLATFORM_ADMIN)) {
            return;
        }
        if (role == RESTAURANT_ADMIN || !scope.permitsAt(restaurantId, AccessPermission.STAFF_ADMIN)) {
            throw new AccessDeniedException("No puedes administrar ese rol en este ámbito.");
        }
    }

    private void requireRestaurantRole(Long restaurantId, AccessRole role) {
        if (restaurantId == null || restaurantId.equals(DefaultsIds.DEFAULT_RESTAURANT_ID)
                || role == null || !role.isRestaurantRole()) {
            throw new AccessDeniedException("El rol exige una sede válida.");
        }
    }

    private void requireActiveRestaurant(Long id) {
        if (!restaurants.existsByIdAndActiveTrue(id)) {
            throw new AccessDeniedException("La sede no está activa.");
        }
    }

    private Set<AccessRole> globalRolesOf(User user) {
        Set<AccessRole> global = EnumSet.noneOf(AccessRole.class);
        globalGrants.findByUserId(user.getId()).forEach(grant -> global.add(grant.getRole()));
        if (user instanceof Client && user.getRoles().contains(UserRole.CLIENT)) {
            global.add(CLIENT);
        }
        return global;
    }

    @Transactional(readOnly = true)
    public User requireActiveAccount(Long id) {
        return activeAccount(id).orElseThrow(() -> new AccessDeniedException("La cuenta no está activa."));
    }

    private Optional<User> activeAccount(Long id) {
        return users.findById(id).filter(user -> user.isEnabled() && user.isAccountNonLocked()
                && user.isAccountNonExpired() && user.isCredentialsNonExpired());
    }

    private void lockUsers(Long actorId, Long userId) {
        // Lock in ID order so concurrent assignment, revocation and invitation use see the latest grants.
        lockUser(Math.min(actorId, userId));
        if (!actorId.equals(userId)) {
            lockUser(Math.max(actorId, userId));
        }
    }

    private void lockUser(Long id) {
        users.lockIdentity(id).orElseThrow(() -> new AccessDeniedException("La cuenta no existe."));
    }

    private void record(AccessAudit.Action action, Long actorId, Long userId, AccessRole role,
                        Long fromId, Long toId, UUID invitationId, Instant now) {
        audit.save(new AccessAudit(action, actorId, userId, role, fromId, toId, invitationId, now));
    }

    private AccessDeniedException invalidInvitation() {
        return new AccessDeniedException("La invitación no está disponible.");
    }

    private static String digest(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 no está disponible.", e);
        }
    }

    public record IssuedInvitation(UUID id, String token, Instant expiresAt) {
        @Override
        public String toString() {
            return "IssuedInvitation[id=" + id + ", expiresAt=" + expiresAt + "]";
        }
    }
}
