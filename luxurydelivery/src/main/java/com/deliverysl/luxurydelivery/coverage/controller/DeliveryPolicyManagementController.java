package com.deliverysl.luxurydelivery.coverage.controller;

import com.deliverysl.luxurydelivery.coverage.dto.DeliveryPolicyManagement.Replacement;
import com.deliverysl.luxurydelivery.coverage.dto.DeliveryPolicyManagement.Snapshot;
import com.deliverysl.luxurydelivery.coverage.service.DeliveryPolicyManagementService;
import com.deliverysl.luxurydelivery.coverage.service.DeliveryPolicyManagementService.PolicyProblem;
import com.deliverysl.luxurydelivery.user.model.User;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.regex.Pattern;

@RestController
@Profile("postgres")
@RequiredArgsConstructor
@SecurityRequirement(name = "bearerAuth")
@RequestMapping("/api/v1/coverage/restaurants/{restaurantId}/policy")
public class DeliveryPolicyManagementController {
    private static final Pattern RESTAURANT_ID = Pattern.compile("[1-9][0-9]{0,18}");

    private final DeliveryPolicyManagementService policies;

    @GetMapping
    @Operation(operationId = "getDeliveryPolicy", summary = "Consultar la política de reparto de una sede")
    public ResponseEntity<Snapshot> read(@Parameter(hidden = true) @AuthenticationPrincipal User actor,
                                         @PathVariable String restaurantId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(policies.read(actorId(actor), parseRestaurantId(restaurantId)));
    }

    @PutMapping
    @Operation(operationId = "replaceDeliveryPolicy", summary = "Reemplazar la política de reparto de una sede")
    public ResponseEntity<Snapshot> replace(@Parameter(hidden = true) @AuthenticationPrincipal User actor,
                                            @PathVariable String restaurantId,
                                            @RequestBody @Valid Replacement replacement) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(policies.replace(actorId(actor), parseRestaurantId(restaurantId), replacement));
    }

    @ExceptionHandler(PolicyProblem.class)
    ResponseEntity<ProblemDetail> policyProblem(PolicyProblem failure) {
        return ResponseEntity.of(failure.getBody()).cacheControl(CacheControl.noStore()).build();
    }

    private static long actorId(User actor) {
        if (actor == null) {
            throw new AccessDeniedException("Se requiere una cuenta de administración.");
        }
        return actor.getId();
    }

    private static long parseRestaurantId(String id) {
        if (RESTAURANT_ID.matcher(id).matches()) {
            try {
                return Long.parseLong(id);
            } catch (NumberFormatException ignored) {
                // A 19-digit identifier can still be outside the range of the database key.
            }
        }
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "El identificador de sede no es válido.");
    }
}
