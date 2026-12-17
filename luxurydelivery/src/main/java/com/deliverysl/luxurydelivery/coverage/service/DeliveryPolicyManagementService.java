package com.deliverysl.luxurydelivery.coverage.service;

import com.deliverysl.luxurydelivery.coverage.dto.DeliveryPolicyManagement.*;
import com.deliverysl.luxurydelivery.coverage.model.WeeklyOpening;
import com.deliverysl.luxurydelivery.coverage.repository.DeliveryPolicyManagementRepository;
import com.deliverysl.luxurydelivery.restaurant.exception.RestaurantNotFoundException;
import com.deliverysl.luxurydelivery.user.repository.UserRepository;
import com.deliverysl.luxurydelivery.user.service.AccessScopeService;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.ErrorResponseException;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.*;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static com.deliverysl.luxurydelivery.user.model.AccessPermission.CATALOG_ADMIN;
import static com.deliverysl.luxurydelivery.utils.DefaultsIds.DEFAULT_RESTAURANT_ID;

@Service
@Profile("postgres")
@RequiredArgsConstructor
public class DeliveryPolicyManagementService {
    private static final Set<String> TIME_ZONES = ZoneId.getAvailableZoneIds();

    private final DeliveryPolicyManagementRepository policies;
    private final AccessScopeService access;
    private final UserRepository users;
    private final JsonMapper json;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Snapshot read(long actorId, long restaurantId) {
        requireCatalogAccess(actorId, restaurantId);
        return snapshot(restaurantId);
    }

    @Transactional
    public Snapshot replace(long actorId, long restaurantId, Replacement replacement) {
        // Same lock order as catalog management: protect against membership revocation and site deactivation.
        users.lockIdentity(actorId).orElseThrow(() -> new AccessDeniedException("La cuenta no existe."));
        requireCatalogAccess(actorId, restaurantId);
        if (!policies.lockActiveRestaurant(restaurantId)) {
            throw new RestaurantNotFoundException(restaurantId);
        }

        Snapshot current = snapshot(restaurantId);
        if (!current.revision().equals(replacement.expectedRevision())) {
            throw new PolicyProblem(HttpStatus.CONFLICT, "coverage.policy-conflict",
                    "La política ha cambiado. Vuelve a leerla antes de guardar.");
        }
        validate(replacement.policy());
        policies.replace(restaurantId, replacement.policy());
        return snapshot(restaurantId);
    }

    private void requireCatalogAccess(long actorId, long restaurantId) {
        var scope = access.resolve(actorId);
        if (scope.memberships().stream().noneMatch(m -> m.permissions().contains(CATALOG_ADMIN))) {
            throw new AccessDeniedException("Se requiere administración de catálogo.");
        }
        if (restaurantId == DEFAULT_RESTAURANT_ID || !scope.permitsAt(restaurantId, CATALOG_ADMIN)) {
            throw new RestaurantNotFoundException(restaurantId);
        }
    }

    private Snapshot snapshot(long restaurantId) {
        String id = Long.toString(restaurantId);
        Policy policy = policies.find(restaurantId).orElse(null);
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            byte[] state = json.writeValueAsBytes(new Snapshot(id, "", policy));
            return new Snapshot(id, HexFormat.of().formatHex(digest.digest(state)), policy);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 no está disponible.", ex);
        }
    }

    private static void validate(Policy policy) {
        if (!TIME_ZONES.contains(policy.timeZone())) {
            throw invalid("policy.timeZone", "Selecciona un identificador de zona horaria IANA.");
        }
        Set<WeeklyOpening> openings = new HashSet<>();
        for (int i = 0; i < policy.openings().size(); i++) {
            Opening opening = policy.openings().get(i);
            LocalTime opensAt = LocalTime.parse(opening.opensAt());
            LocalTime closesAt = LocalTime.parse(opening.closesAt());
            String field = "policy.openings[" + i + "].closesAt";
            if (opensAt.equals(closesAt) && !opensAt.equals(LocalTime.MIDNIGHT)) {
                throw invalid(field, "La apertura y el cierre solo pueden coincidir a medianoche (día completo).");
            }
            if (!openings.add(new WeeklyOpening(DayOfWeek.valueOf(opening.day()), opensAt, closesAt))) {
                throw invalid(field, "Este tramo semanal está duplicado.");
            }
        }
        Set<Instant> closureStarts = new HashSet<>();
        for (int i = 0; i < policy.closures().size(); i++) {
            Closure closure = policy.closures().get(i);
            String field = "policy.closures[" + i + "].";
            Instant start = parseInstant(closure.startsAt(), field + "startsAt");
            Instant end = parseInstant(closure.endsAt(), field + "endsAt");
            if (!end.isAfter(start)) {
                throw invalid(field + "endsAt", "El final del cierre debe ser posterior al inicio.");
            }
            if (!closureStarts.add(start)) {
                throw invalid(field + "startsAt", "Ya existe un cierre con el mismo instante de inicio.");
            }
        }
    }

    private static Instant parseInstant(String value, String field) {
        try {
            var utc = OffsetDateTime.parse(value).withOffsetSameInstant(ZoneOffset.UTC);
            if (utc.getYear() >= 1 && utc.getYear() <= 9999) {
                return utc.toInstant();
            }
        } catch (DateTimeException ignored) {
            // Return the same field error for invalid calendar values and instants outside the API range.
        }
        throw invalid(field, "Indica una fecha y hora válida con desplazamiento UTC.");
    }

    private static PolicyProblem invalid(String field, String detail) {
        var problem = new PolicyProblem(HttpStatus.UNPROCESSABLE_CONTENT, "coverage.invalid-policy", detail);
        problem.getBody().setProperty("fields", Map.of(field, List.of(detail)));
        return problem;
    }

    public static final class PolicyProblem extends ErrorResponseException {
        private PolicyProblem(HttpStatus status, String code, String detail) {
            super(status, ProblemDetail.forStatusAndDetail(status, detail), null);
            getBody().setType(URI.create("urn:luxury:problem:" + code.replace('.', ':')));
            getBody().setProperty("code", code);
            getBody().setProperty("traceId", UUID.randomUUID().toString().replace("-", ""));
        }
    }
}
