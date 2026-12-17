package com.deliverysl.luxurydelivery.catalog.controller;

import com.deliverysl.luxurydelivery.catalog.dto.PublicCatalog.MenuPage;
import com.deliverysl.luxurydelivery.catalog.dto.PublicCatalog.RestaurantPage;
import com.deliverysl.luxurydelivery.catalog.service.PublicCatalogService;
import com.deliverysl.luxurydelivery.security.jwt.access.JwtTokenException;
import com.deliverysl.luxurydelivery.user.model.User;
import com.deliverysl.luxurydelivery.user.service.AccessScopeService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.Set;
import java.util.UUID;

import static com.deliverysl.luxurydelivery.user.model.AccessPermission.CHECKOUT_WRITE;

@RestController
@RequiredArgsConstructor
@SecurityRequirements
public class PublicCatalogController {
    public static final String RESTAURANTS_PATH = CatalogManagementController.PATH;
    public static final String MENU_PATH = RESTAURANTS_PATH + "/{restaurantId}/menu";

    private static final String POSTAL_CODE = "[0-9]{5}";
    private static final String EXISTING_ID = "[1-9][0-9]{0,18}";
    private static final String ADDRESS_ID = "[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}";
    private static final Set<String> RESTAURANT_PARAMS = Set.of("postalCode", "addressId", "typeId", "search", "page", "size");
    private static final Set<String> MENU_PARAMS = Set.of("postalCode", "addressId", "categoryId", "search", "page", "size");

    private final PublicCatalogService catalog;
    private final AccessScopeService access;

    @GetMapping(RESTAURANTS_PATH)
    @Operation(operationId = "listPublicRestaurants", summary = "Explorar restaurantes por código postal o dirección verificada propia",
            description = "Envía exactamente uno: postalCode (sin sesión) o addressId (cliente autenticado titular).")
    public ResponseEntity<RestaurantPage> list(
            @RequestParam(required = false) @Pattern(regexp = POSTAL_CODE) String postalCode,
            @RequestParam(required = false) @Pattern(regexp = ADDRESS_ID) String addressId,
            @RequestParam(required = false) @Pattern(regexp = EXISTING_ID) String typeId,
            @RequestParam(defaultValue = "") @Size(max = 100) String search,
            @RequestParam(defaultValue = "0") @Min(0) @Max(1_000_000) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size,
            @Parameter(hidden = true) @AuthenticationPrincipal User actor,
            @Parameter(hidden = true) @RequestParam MultiValueMap<String, String> parameters) {
        requireKnownParameters(parameters, RESTAURANT_PARAMS);
        requireLocation(postalCode, addressId);
        var type = parseId(typeId);
        if (addressId == null) {
            return ResponseEntity.ok(catalog.listByPostalCode(postalCode, type, search, page, size));
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(
                catalog.listByVerifiedAddress(UUID.fromString(addressId), customerId(actor), type, search, page, size));
    }

    @GetMapping(MENU_PATH)
    @Operation(operationId = "getPublicMenu", summary = "Consultar una carta por código postal o dirección verificada propia",
            description = "Envía exactamente uno: postalCode (sin sesión) o addressId (cliente autenticado titular).")
    public ResponseEntity<MenuPage> menu(
            @PathVariable @Pattern(regexp = EXISTING_ID) String restaurantId,
            @RequestParam(required = false) @Pattern(regexp = POSTAL_CODE) String postalCode,
            @RequestParam(required = false) @Pattern(regexp = ADDRESS_ID) String addressId,
            @RequestParam(required = false) @Pattern(regexp = EXISTING_ID) String categoryId,
            @RequestParam(defaultValue = "") @Size(max = 100) String search,
            @RequestParam(defaultValue = "0") @Min(0) @Max(1_000_000) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size,
            @Parameter(hidden = true) @AuthenticationPrincipal User actor,
            @Parameter(hidden = true) @RequestParam MultiValueMap<String, String> parameters) {
        requireKnownParameters(parameters, MENU_PARAMS);
        requireLocation(postalCode, addressId);
        var site = parseId(restaurantId);
        var category = parseId(categoryId);
        if (addressId == null) {
            return ResponseEntity.ok(catalog.menuByPostalCode(postalCode, site, category, search, page, size));
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(
                catalog.menuByVerifiedAddress(UUID.fromString(addressId), customerId(actor), site, category, search, page, size));
    }

    private long customerId(User actor) {
        if (actor == null) {
            throw new JwtTokenException("Session is no longer active");
        }
        if (!access.permitsGlobally(actor.getId(), CHECKOUT_WRITE)) {
            throw new AccessDeniedException("Se requiere una cuenta de cliente.");
        }
        return actor.getId();
    }

    private static void requireLocation(String postalCode, String addressId) {
        if ((postalCode == null) == (addressId == null)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Indica solo postalCode o addressId.");
        }
    }

    private static void requireKnownParameters(MultiValueMap<String, String> parameters, Set<String> allowed) {
        if (parameters.entrySet().stream().anyMatch(entry -> !allowed.contains(entry.getKey()) || entry.getValue().size() != 1)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Usa un único valor por parámetro admitido.");
        }
    }

    private static Long parseId(String id) {
        try {
            return id == null ? null : Long.valueOf(id);
        } catch (NumberFormatException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "El identificador no es válido.");
        }
    }
}
