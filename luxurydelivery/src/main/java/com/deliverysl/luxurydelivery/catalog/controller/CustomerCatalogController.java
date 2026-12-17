package com.deliverysl.luxurydelivery.catalog.controller;

import com.deliverysl.luxurydelivery.catalog.dto.CustomerRestaurant;
import com.deliverysl.luxurydelivery.catalog.service.CustomerCatalogService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@Tag(name = "Catálogo público")
@RestController
@RequiredArgsConstructor
public class CustomerCatalogController {
    public static final String NEARBY_PATH = "/catalog/nearby";

    private final CustomerCatalogService catalog;

    @GetMapping(NEARBY_PATH)
    @Operation(summary = "Consultar restaurantes y cartas que reparten en un código postal, sin iniciar sesión")
    public List<CustomerRestaurant> nearby(@RequestParam @Pattern(regexp = "[0-9]{5}") String postalCode) {
        return catalog.nearby(postalCode);
    }
}
