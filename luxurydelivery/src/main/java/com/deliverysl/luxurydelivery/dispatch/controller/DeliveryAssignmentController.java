package com.deliverysl.luxurydelivery.dispatch.controller;

import com.deliverysl.luxurydelivery.dispatch.dto.DeliveryAssignmentDTO;
import com.deliverysl.luxurydelivery.dispatch.dto.DeliveryAssignmentDTO.Command;
import com.deliverysl.luxurydelivery.dispatch.dto.DeliveryAssignmentDTO.DeliveryPin;
import com.deliverysl.luxurydelivery.dispatch.service.DeliveryAssignmentService;
import com.deliverysl.luxurydelivery.user.model.User;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
@SecurityRequirement(name = "bearerAuth")
@Profile("postgres & dispatch & delivery-proof")
@RequiredArgsConstructor
public class DeliveryAssignmentController {
    private final DeliveryAssignmentService assignments;

    @GetMapping("/rider/assignment")
    @Operation(operationId = "getMyActiveAssignment", summary = "Consultar el encargo activo del rider")
    public ResponseEntity<DeliveryAssignmentDTO> current(
            @Parameter(hidden = true) @AuthenticationPrincipal User actor) {
        return assignments.current(actor.getId()).map(DeliveryAssignmentController::privateResponse)
                .orElseGet(() -> ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build());
    }

    @GetMapping("/assignments/{assignmentId}")
    @Operation(operationId = "getAssignment", summary = "Consultar una asignación propia")
    public ResponseEntity<DeliveryAssignmentDTO> detail(
            @Parameter(hidden = true) @AuthenticationPrincipal User actor, @PathVariable UUID assignmentId) {
        return privateResponse(assignments.detail(actor.getId(), assignmentId));
    }

    @PostMapping("/assignments/{assignmentId}/actions")
    @Operation(operationId = "actOnAssignment", summary = "Confirmar recogida o entrega con PIN")
    public ResponseEntity<DeliveryAssignmentDTO> act(
            @Parameter(hidden = true) @AuthenticationPrincipal User actor, @PathVariable UUID assignmentId,
            @Valid @RequestBody Command command) {
        return privateResponse(assignments.act(actor.getId(), assignmentId, command));
    }

    @GetMapping("/orders/{orderId}/delivery-pin")
    @Operation(operationId = "getDeliveryPin", summary = "Consultar el PIN vigente de un pedido propio")
    public ResponseEntity<DeliveryPin> pin(
            @Parameter(hidden = true) @AuthenticationPrincipal User actor, @PathVariable @Positive long orderId) {
        return privateResponse(assignments.pin(actor.getId(), orderId));
    }

    private static <T> ResponseEntity<T> privateResponse(T value) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);
    }
}
