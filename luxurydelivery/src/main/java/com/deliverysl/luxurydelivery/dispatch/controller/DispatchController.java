package com.deliverysl.luxurydelivery.dispatch.controller;

import com.deliverysl.luxurydelivery.dispatch.dto.DispatchOfferDTO;
import com.deliverysl.luxurydelivery.dispatch.dto.DispatchOfferDTO.Availability;
import com.deliverysl.luxurydelivery.dispatch.dto.DispatchOfferDTO.Issue;
import com.deliverysl.luxurydelivery.dispatch.dto.DispatchOfferDTO.Page;
import com.deliverysl.luxurydelivery.dispatch.dto.DispatchOfferDTO.Response;
import com.deliverysl.luxurydelivery.dispatch.dto.EligibleRider;
import com.deliverysl.luxurydelivery.dispatch.service.DispatchService;
import com.deliverysl.luxurydelivery.user.model.User;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Positive;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
@SecurityRequirement(name = "bearerAuth")
@Profile("postgres & dispatch")
@RequiredArgsConstructor
public class DispatchController {
    private final DispatchService dispatch;

    @GetMapping("/dispatch/restaurants/{restaurantId}/eligible-riders")
    @Operation(operationId = "listEligibleRiders", summary = "Consultar riders elegibles para recibir ofertas en una sede")
    public ResponseEntity<EligibleRider.Page> listEligibleRiders(
            @Parameter(hidden = true) @AuthenticationPrincipal User actor,
            @PathVariable @Positive long restaurantId,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(dispatch.listEligibleRiders(actor.getId(), restaurantId, page, size));
    }

    @PutMapping("/rider/availability")
    @Operation(operationId = "updateRiderAvailability", summary = "Fijar disponibilidad del rider de la sesión")
    public ResponseEntity<Availability> updateAvailability(
            @Parameter(hidden = true) @AuthenticationPrincipal User actor,
            @RequestParam(required = false) @Positive Long restaurantId, @Valid @RequestBody Availability request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(dispatch.updateAvailability(actor.getId(), restaurantId, request));
    }

    @PostMapping("/orders/{orderId}/offers")
    @Operation(operationId = "createOffer", summary = "Emitir una oferta para un rider disponible")
    public ResponseEntity<DispatchOfferDTO> issue(
            @Parameter(hidden = true) @AuthenticationPrincipal User actor,
            @PathVariable @Positive long orderId, @Valid @RequestBody Issue request) {
        var result = dispatch.issue(actor.getId(), orderId, request);
        return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .cacheControl(CacheControl.noStore()).body(result.offer());
    }

    @GetMapping("/orders/{orderId}/offers")
    @Operation(operationId = "listOrderOffers", summary = "Consultar ofertas privadas del pedido")
    public ResponseEntity<Page> listForOrder(
            @Parameter(hidden = true) @AuthenticationPrincipal User actor, @PathVariable @Positive long orderId,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(dispatch.listForOrder(actor.getId(), orderId, page, size));
    }

    @GetMapping("/rider/offers")
    @Operation(operationId = "listMyOffers", summary = "Consultar ofertas propias vigentes, sin datos de entrega")
    public ResponseEntity<Page> listMine(
            @Parameter(hidden = true) @AuthenticationPrincipal User actor,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(dispatch.listMine(actor.getId(), page, size));
    }

    @PostMapping("/rider/offers/{offerId}/actions")
    @Operation(operationId = "actOnOffer", summary = "Responder a una oferta propia")
    public ResponseEntity<DispatchOfferDTO> respond(
            @Parameter(hidden = true) @AuthenticationPrincipal User actor,
            @PathVariable UUID offerId, @Valid @RequestBody Response request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(dispatch.respond(actor.getId(), offerId, request));
    }

}
