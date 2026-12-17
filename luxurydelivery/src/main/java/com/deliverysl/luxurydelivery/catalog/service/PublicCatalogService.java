package com.deliverysl.luxurydelivery.catalog.service;

import com.deliverysl.luxurydelivery.catalog.dto.PublicCatalog.*;
import com.deliverysl.luxurydelivery.catalog.repository.PublicCatalogRepository;
import com.deliverysl.luxurydelivery.catalog.repository.PublicCatalogRepository.AllergenName;
import com.deliverysl.luxurydelivery.catalog.repository.VerifiedCatalogRepository;
import com.deliverysl.luxurydelivery.coverage.service.DeliveryEligibility;
import com.deliverysl.luxurydelivery.coverage.service.DeliveryEligibility.Eligible;
import com.deliverysl.luxurydelivery.coverage.service.DeliveryEligibility.Ineligible;
import com.deliverysl.luxurydelivery.coverage.service.DeliveryEligibility.Reason;
import com.deliverysl.luxurydelivery.coverage.service.DeliveryEligibility.Result;
import com.deliverysl.luxurydelivery.coverage.service.VerifiedDeliveryCoverage;
import com.deliverysl.luxurydelivery.coverage.service.VerifiedDeliveryCoverage.VerifiedPoint;
import com.deliverysl.luxurydelivery.geo.service.VerifiedAddressResolver;
import com.deliverysl.luxurydelivery.geo.service.VerifiedAddressResolver.VerifiedAddress;
import com.deliverysl.luxurydelivery.product.model.Product;
import com.deliverysl.luxurydelivery.restaurant.model.Restaurant;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import static com.deliverysl.luxurydelivery.catalog.dto.PublicCatalog.CoverageMode.APPROXIMATE_POSTAL_CODE;
import static com.deliverysl.luxurydelivery.catalog.dto.PublicCatalog.CoverageMode.VERIFIED_ADDRESS;
import static com.deliverysl.luxurydelivery.utils.DefaultsIds.DEFAULT_TYPE_ID;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class PublicCatalogService {
    private final PublicCatalogRepository catalog;
    private final DeliveryEligibility eligibility;
    private final ObjectProvider<VerifiedAddressResolver> addresses;
    private final ObjectProvider<VerifiedDeliveryCoverage> verifiedCoverage;
    private final ObjectProvider<VerifiedCatalogRepository> verifiedCatalog;

    public RestaurantPage listByPostalCode(String postalCode, Long typeId, String search, int page, int size) {
        var term = search.strip();
        var slice = catalog.findRestaurants(postalCode, typeId, term, PageRequest.of(page, size));
        var now = Instant.now();
        var items = slice.map(restaurant -> summary(restaurant, eligibility.checkPostalCode(restaurant, postalCode, now)))
                .getContent();
        boolean filtered = typeId != null || !term.isEmpty();
        boolean noFilterResults = filtered && items.isEmpty() && page == 0
                && catalog.findRestaurants(postalCode, null, "", PageRequest.of(0, 1)).hasContent();
        var empty = emptyState(items, page, noFilterResults, EmptyCode.NO_POSTAL_RESULTS);
        return new RestaurantPage(APPROXIMATE_POSTAL_CODE, "EUR", items, page, size, slice.hasNext(), empty);
    }

    public RestaurantPage listByVerifiedAddress(UUID addressId, long customerId, Long typeId, String search, int page, int size) {
        var catalog = requireVerification(verifiedCatalog);
        var point = verifiedPoint(addressId, customerId, () -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                "La dirección verificada no está disponible. Revisa la dirección o elige otra."));
        var now = Instant.now();
        var term = search.strip();
        var slice = catalog.findRestaurants(point, now, typeId, term, PageRequest.of(page, size));
        var items = slice.getContent();
        boolean filtered = typeId != null || !term.isEmpty();
        boolean noFilterResults = filtered && items.isEmpty() && page == 0
                && catalog.findRestaurants(point, now, null, "", PageRequest.of(0, 1)).hasContent();
        var empty = emptyState(items, page, noFilterResults, EmptyCode.NO_ADDRESS_RESULTS);
        return new RestaurantPage(VERIFIED_ADDRESS, "EUR", items, page, size, slice.hasNext(), empty);
    }

    public MenuPage menuByPostalCode(String postalCode, long restaurantId, Long categoryId, String search, int page, int size) {
        var restaurant = catalog.findRestaurant(postalCode, restaurantId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "No hay una carta para esta sede y código postal. Vuelve al listado o cambia el código postal."));
        var result = eligibility.checkPostalCode(restaurant, postalCode, Instant.now());
        return menu(restaurant, postalCode, APPROXIMATE_POSTAL_CODE, result, categoryId, search, PageRequest.of(page, size));
    }

    public MenuPage menuByVerifiedAddress(UUID addressId, long customerId, long restaurantId, Long categoryId, String search,
                                         int page, int size) {
        var coverage = requireVerification(verifiedCoverage);
        var point = verifiedPoint(addressId, customerId, PublicCatalogService::verifiedMenuNotFound);
        var restaurant = catalog.findRestaurant(null, restaurantId).orElseThrow(PublicCatalogService::verifiedMenuNotFound);
        var result = coverage.check(restaurantId, point, Instant.now());
        if (result instanceof Ineligible(var reason)) {
            if (reason != Reason.CLOSED && reason != Reason.PAUSED) {
                throw verifiedMenuNotFound();
            }
            // Pulling a menu requires confirmed coverage; pauses and closures take precedence over the zone check.
            return new MenuPage(VERIFIED_ADDRESS, "EUR", summary(restaurant, result), List.of(), page, size, false,
                    EmptyCode.DELIVERY_UNAVAILABLE.state());
        }
        return menu(restaurant, null, VERIFIED_ADDRESS, result, categoryId, search, PageRequest.of(page, size));
    }

    private VerifiedPoint verifiedPoint(UUID addressId, long customerId, Supplier<ResponseStatusException> notFound) {
        return requireVerification(addresses).resolve(addressId, customerId).map(VerifiedAddress::point).orElseThrow(notFound);
    }

    private static <T> T requireVerification(ObjectProvider<T> provider) {
        var adapter = provider.getIfAvailable();
        if (adapter == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "La consulta por dirección verificada no está disponible.");
        }
        return adapter;
    }

    private MenuPage menu(Restaurant restaurant, String postalCode, CoverageMode mode, Result result,
                          Long categoryId, String search, PageRequest pageable) {
        var term = search.strip();
        var slice = catalog.findMenu(postalCode, restaurant.getId(), categoryId, term, pageable);
        var productIds = slice.getContent().stream().map(Product::getId).toList();
        var allergens = productIds.isEmpty() ? Map.<Long, List<String>>of() : catalog.findAllergenNames(productIds).stream()
                .collect(Collectors.groupingBy(AllergenName::getProductId,
                        Collectors.mapping(AllergenName::getName, Collectors.toList())));
        var items = slice.map(product -> menuItem(product, allergens.getOrDefault(product.getId(), List.of()))).getContent();
        var empty = emptyState(items, pageable.getPageNumber(), categoryId != null || !term.isEmpty(), EmptyCode.EMPTY_MENU);
        return new MenuPage(mode, "EUR", summary(restaurant, result), items, pageable.getPageNumber(),
                pageable.getPageSize(), slice.hasNext(), empty);
    }

    private static ResponseStatusException verifiedMenuNotFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND,
                "No hay una carta para esta sede y dirección. Revisa la dirección o elige otra sede.");
    }

    private RestaurantSummary summary(Restaurant restaurant, Result result) {
        var type = restaurant.getType();
        boolean publicType = type != null && type.isActive() && type.getId() != DEFAULT_TYPE_ID;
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
