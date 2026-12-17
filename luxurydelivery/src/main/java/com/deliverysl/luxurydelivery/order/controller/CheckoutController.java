package com.deliverysl.luxurydelivery.order.controller;

import com.deliverysl.luxurydelivery.order.dto.CheckoutDTO.*;
import com.deliverysl.luxurydelivery.order.exception.OrderWorkflowException;
import com.deliverysl.luxurydelivery.order.service.CheckoutService;
import com.deliverysl.luxurydelivery.user.model.User;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;
import java.util.regex.Pattern;

@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
@Tag(name = "Cotización y checkout v1")
@SecurityRequirement(name = "bearerAuth")
public class CheckoutController {
    private static final Pattern UUID_HEADER = Pattern.compile(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

    private final CheckoutService checkout;

    @PostMapping("/quotes")
    @Operation(operationId = "createQuote", summary = "Cotizar la revisión del carrito del cliente")
    @ApiResponse(responseCode = "201", description = "Cotización creada", useReturnTypeSchema = true)
    public ResponseEntity<Quote> quote(@Parameter(hidden = true) @AuthenticationPrincipal User actor,
                                       @Valid @RequestBody QuoteRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                .body(checkout.quote(actor, request));
    }

    @PostMapping("/checkouts")
    @Operation(operationId = "createCheckout", summary = "Crear o recuperar un intento de checkout del cliente")
    @ApiResponse(responseCode = "201", description = "Intento creado", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "200", description = "Intento recuperado", useReturnTypeSchema = true)
    public ResponseEntity<Checkout> start(@Parameter(hidden = true) @AuthenticationPrincipal User actor,
                                          @RequestHeader("Idempotency-Key") String key,
                                          @Valid @RequestBody CheckoutRequest request) {
        if (!UUID_HEADER.matcher(key).matches()) {
            throw new OrderWorkflowException(HttpStatus.BAD_REQUEST, "checkout.invalid-key",
                    "Idempotency-Key debe ser un UUID.");
        }
        var result = checkout.start(actor, UUID.fromString(key), request);
        return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .cacheControl(CacheControl.noStore()).body(result.checkout());
    }

    @GetMapping("/checkouts/{checkoutId}")
    @Operation(operationId = "getCheckout", summary = "Recuperar el pago y el reembolso del cliente propietario")
    public ResponseEntity<Checkout> find(@Parameter(hidden = true) @AuthenticationPrincipal User actor,
                                         @PathVariable UUID checkoutId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(checkout.find(actor, checkoutId));
    }
}
