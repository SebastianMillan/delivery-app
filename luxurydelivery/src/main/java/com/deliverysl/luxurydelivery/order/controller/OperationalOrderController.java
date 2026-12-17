package com.deliverysl.luxurydelivery.order.controller;

import com.deliverysl.luxurydelivery.order.dto.OperationalOrderCommand;
import com.deliverysl.luxurydelivery.order.dto.OperationalOrderDTO;
import com.deliverysl.luxurydelivery.order.dto.OperationalOrderDTO.View;
import com.deliverysl.luxurydelivery.order.model.StateOrder;
import com.deliverysl.luxurydelivery.order.service.OperationalOrderService;
import com.deliverysl.luxurydelivery.order.service.OrderService;
import com.deliverysl.luxurydelivery.user.model.User;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Positive;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/orders")
@SecurityRequirement(name = "bearerAuth")
@RequiredArgsConstructor
public class OperationalOrderController {
    private final OperationalOrderService orders;
    private final OrderService commands;

    @GetMapping
    @Operation(operationId = "listOrders", summary = "Consultar las bandejas de cocina y despacho")
    public ResponseEntity<OperationalOrderDTO.Page> list(
            @Parameter(hidden = true) @AuthenticationPrincipal User actor,
            @RequestParam View view, @RequestParam(required = false) @Positive Long restaurantId,
            @RequestParam(required = false) StateOrder state,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(orders.list(actor, view, restaurantId, state, page, size));
    }

    @GetMapping("/{orderId}")
    @Operation(operationId = "getOrder", summary = "Consultar el detalle privado de cocina o despacho")
    public ResponseEntity<OperationalOrderDTO> get(
            @Parameter(hidden = true) @AuthenticationPrincipal User actor,
            @PathVariable @Positive Long orderId, @RequestParam View view) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(orders.detail(actor, view, orderId));
    }

    @PostMapping("/{orderId}/actions")
    @Operation(operationId = "actOnOrder", summary = "Ejecutar una acción de cocina o cancelar un pedido propio")
    @ApiResponse(responseCode = "200", description = "Vista privada del pedido",
            content = @Content(schema = @Schema(oneOf = {
                    OperationalOrderDTO.Kitchen.class, OperationalOrderDTO.Client.class})))
    public ResponseEntity<OperationalOrderDTO> act(
            @Parameter(hidden = true) @AuthenticationPrincipal User actor,
            @PathVariable @Positive Long orderId, @Valid @RequestBody OperationalOrderCommand command) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(commands.actV1(actor, orderId, command));
    }
}
