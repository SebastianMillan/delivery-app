package com.deliverysl.luxurydelivery.catalog.service;

import com.deliverysl.luxurydelivery.catalog.dto.PublicCatalog.*;
import com.deliverysl.luxurydelivery.catalog.repository.PublicCatalogRepository;
import com.deliverysl.luxurydelivery.catalog.repository.PublicCatalogRepository.AllergenName;
import com.deliverysl.luxurydelivery.coverage.service.DeliveryEligibility;
import com.deliverysl.luxurydelivery.coverage.service.DeliveryEligibility.Eligible;
import com.deliverysl.luxurydelivery.coverage.service.DeliveryEligibility.Ineligible;
import com.deliverysl.luxurydelivery.coverage.service.DeliveryEligibility.Reason;
import com.deliverysl.luxurydelivery.product.model.Product;
import com.deliverysl.luxurydelivery.restaurant.model.Restaurant;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static com.deliverysl.luxurydelivery.catalog.dto.PublicCatalog.CoverageMode.APPROXIMATE_POSTAL_CODE;
import static com.deliverysl.luxurydelivery.utils.DefaultsIds.DEFAULT_TYPE_ID;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class PublicCatalogService {
    private final PublicCatalogRepository catalog;
    private final DeliveryEligibility eligibility;

    public RestaurantPage listByPostalCode(String postalCode, Long typeId, String search, int page, int size) {
        var term = search.strip();
        var slice = catalog.findRestaurants(postalCode, typeId, term, PageRequest.of(page, size));
        var now = Instant.now();
        var items = slice.map(restaurant -> summary(restaurant, postalCode, now)).getContent();
        boolean filtered = typeId != null || !term.isEmpty();
        boolean noFilterResults = filtered && items.isEmpty() && page == 0
                && catalog.findRestaurants(postalCode, null, "", PageRequest.of(0, 1)).hasContent();
        var empty = emptyState(items, page, noFilterResults, EmptyCode.NO_POSTAL_RESULTS);
        return new RestaurantPage(APPROXIMATE_POSTAL_CODE, "EUR", items, page, size, slice.hasNext(), empty);
    }

    public MenuPage menuByPostalCode(String postalCode, long restaurantId, Long categoryId, String search, int page, int size) {
        var restaurant = catalog.findRestaurant(postalCode, restaurantId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "No hay una carta para esta sede y código postal. Vuelve al listado o cambia el código postal."));
        var term = search.strip();
        var slice = catalog.findMenu(postalCode, restaurantId, categoryId, term, PageRequest.of(page, size));
        var productIds = slice.getContent().stream().map(Product::getId).toList();
        var allergens = productIds.isEmpty() ? Map.<Long, List<String>>of() : catalog.findAllergenNames(productIds).stream()
                .collect(Collectors.groupingBy(AllergenName::getProductId,
                        Collectors.mapping(AllergenName::getName, Collectors.toList())));
        var items = slice.map(product -> menuItem(product, allergens.getOrDefault(product.getId(), List.of()))).getContent();
        var empty = emptyState(items, page, categoryId != null || !term.isEmpty(), EmptyCode.EMPTY_MENU);
        return new MenuPage(APPROXIMATE_POSTAL_CODE, "EUR", summary(restaurant, postalCode, Instant.now()),
                items, page, size, slice.hasNext(), empty);
    }

    private RestaurantSummary summary(Restaurant restaurant, String postalCode, Instant now) {
        var type = restaurant.getType();
        boolean publicType = type != null && type.isActive() && type.getId() != DEFAULT_TYPE_ID;
        var result = eligibility.checkPostalCode(restaurant, postalCode, now);
        var status = switch (result) {
            case Eligible ignored -> DeliveryStatus.OPEN;
            case Ineligible(var reason) -> reason == Reason.PAUSED ? DeliveryStatus.PAUSED : DeliveryStatus.CLOSED;
        };
        var tariff = result instanceof Eligible available ? available.tariff() : null;
        return new RestaurantSummary(restaurant.getId().toString(), restaurant.getName(), restaurant.getDescription(),
                restaurant.getLocation(), restaurant.getAvatar(), publicType ? type.getId().toString() : null,
                publicType ? type.getName() : null, restaurant.getRating(), status,
                tariff != null ? minorUnits(tariff.fee()) : null, tariff != null ? tariff.leadMinutes() : null);
    }

    private MenuItem menuItem(Product product, List<String> allergens) {
        var category = product.getCategory();
        return new MenuItem(product.getId().toString(), product.getName(), product.getDescription(),
                category.getId().toString(), category.getName(), product.getImage(), minorUnits(product.getPrice()), allergens);
    }

    private static long minorUnits(BigDecimal amount) {
        return amount.movePointRight(2).longValueExact();
    }

    private static EmptyState emptyState(List<?> items, int page, boolean filtered, EmptyCode unfiltered) {
        if (!items.isEmpty()) {
            return null;
        }
        if (page > 0) {
            return EmptyCode.PAGE_OUT_OF_RANGE.state();
        }
        return (filtered ? EmptyCode.NO_FILTER_RESULTS : unfiltered).state();
    }
}
