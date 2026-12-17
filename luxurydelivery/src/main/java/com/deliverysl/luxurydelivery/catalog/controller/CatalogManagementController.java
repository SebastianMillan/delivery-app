package com.deliverysl.luxurydelivery.catalog.controller;

import com.deliverysl.luxurydelivery.catalog.dto.CatalogManagement.*;
import com.deliverysl.luxurydelivery.catalog.service.CatalogManagementService;
import com.deliverysl.luxurydelivery.product.model.MenuStatus;
import com.deliverysl.luxurydelivery.user.model.User;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@RequestMapping(CatalogManagementController.PATH)
@SecurityRequirement(name = "bearerAuth")
public class CatalogManagementController {
    public static final String PATH = "/api/v1/catalog/restaurants";

    private final CatalogManagementService catalog;

    @GetMapping("/{restaurantId}/products")
    @Operation(operationId = "listCatalogProducts", summary = "Buscar productos de la carta de una sede")
    public ItemPage list(@Parameter(hidden = true) @AuthenticationPrincipal User actor, @PathVariable @Positive Long restaurantId,
                         @RequestParam(defaultValue = "") @Size(max = 100) String search,
                         @RequestParam(defaultValue = "0") @Min(0) @Max(1_000_000) int page,
                         @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return catalog.list(actor.getId(), restaurantId, search, page, size);
    }

    @PostMapping("/{restaurantId}/dishes")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(operationId = "createCatalogDish", summary = "Crear un plato en borrador en una sede")
    public Item createDish(@Parameter(hidden = true) @AuthenticationPrincipal User actor, @PathVariable @Positive Long restaurantId,
                           @RequestBody @Valid CreateDish fields) {
        return catalog.createDish(actor.getId(), restaurantId, fields);
    }

    @PutMapping("/{restaurantId}/products/{productId}/publication")
    @Operation(operationId = "setCatalogPublication", summary = "Cambiar la publicación de un producto de una sede")
    public Item updatePublication(@Parameter(hidden = true) @AuthenticationPrincipal User actor, @PathVariable @Positive Long restaurantId,
                                  @PathVariable @Positive Long productId, @RequestBody @Valid Publication fields) {
        return catalog.updatePublication(actor.getId(), restaurantId, productId, MenuStatus.valueOf(fields.status()));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(operationId = "createCatalogRestaurant", summary = "Crear una sede de restaurante")
    public CreatedRestaurant createRestaurant(@Parameter(hidden = true) @AuthenticationPrincipal User actor,
                                               @RequestBody @Valid CreateRestaurant fields) {
        return catalog.createRestaurant(actor.getId(), fields);
    }

    @PutMapping("/{restaurantId}/deactivation")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "deactivateCatalogRestaurant", summary = "Dar de baja una sede conservando sus relaciones")
    public void deactivateRestaurant(@Parameter(hidden = true) @AuthenticationPrincipal User actor,
                                     @PathVariable @Positive Long restaurantId) {
        catalog.deactivateRestaurant(actor.getId(), restaurantId);
    }

    public static boolean matchesPath(String path) {
        return path.equals(PATH) || path.startsWith(PATH + "/");
    }
}
