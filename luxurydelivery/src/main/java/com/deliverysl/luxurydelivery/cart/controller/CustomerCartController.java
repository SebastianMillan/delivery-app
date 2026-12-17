package com.deliverysl.luxurydelivery.cart.controller;

import com.deliverysl.luxurydelivery.cart.dto.CustomerCartDTO;
import com.deliverysl.luxurydelivery.cart.service.CustomerCartService;
import com.deliverysl.luxurydelivery.user.model.Client;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/cart")
@RequiredArgsConstructor
@Tag(name = "Carrito de cliente")
@SecurityRequirement(name = "bearerAuth")
public class CustomerCartController {

    private final CustomerCartService carts;

    @GetMapping
    @Operation(summary = "Consultar el carrito de la cuenta autenticada")
    public CustomerCartDTO get(@Parameter(hidden = true) @AuthenticationPrincipal Client actor) {
        return carts.get(actor);
    }

    @PostMapping("/items")
    @Operation(summary = "Añadir una unidad de un producto del mismo restaurante")
    public CustomerCartDTO add(@Parameter(hidden = true) @AuthenticationPrincipal Client actor,
                               @Valid @RequestBody CustomerCartDTO.AddItem item) {
        return carts.add(actor, item);
    }

    @PutMapping("/items/{id}")
    @Operation(summary = "Cambiar la cantidad; cero elimina el producto. Requiere la revisión actual.")
    public CustomerCartDTO change(@Parameter(hidden = true) @AuthenticationPrincipal Client actor,
                                  @PathVariable @Positive Long id,
                                  @Valid @RequestBody CustomerCartDTO.ChangeQuantity request) {
        return carts.change(actor, id, request);
    }

    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Vaciar el carrito con su revisión actual")
    public void clear(@Parameter(hidden = true) @AuthenticationPrincipal Client actor, @RequestParam UUID revision) {
        carts.clear(actor, revision);
    }
}
