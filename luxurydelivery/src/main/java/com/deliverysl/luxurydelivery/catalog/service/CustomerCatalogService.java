package com.deliverysl.luxurydelivery.catalog.service;

import com.deliverysl.luxurydelivery.catalog.dto.CustomerRestaurant;
import com.deliverysl.luxurydelivery.catalog.dto.CustomerRestaurant.MenuItem;
import com.deliverysl.luxurydelivery.coverage.service.DeliveryEligibility;
import com.deliverysl.luxurydelivery.product.model.Product;
import com.deliverysl.luxurydelivery.product.repository.ProductRepository;
import com.deliverysl.luxurydelivery.restaurant.repository.RestaurantRepository;
import com.deliverysl.luxurydelivery.utils.DefaultsIds;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class CustomerCatalogService {
    private final RestaurantRepository restaurants;
    private final ProductRepository products;
    private final DeliveryEligibility eligibility;

    @Transactional(readOnly = true)
    public List<CustomerRestaurant> nearby(String postalCode) {
        var nearby = restaurants.findByActiveTrueAndDeliveryPostalCodeAndIdNotOrderByNameAscIdAsc(
                postalCode, DefaultsIds.DEFAULT_RESTAURANT_ID);
        if (nearby.isEmpty()) {
            return List.of();
        }

        var ids = nearby.stream().map(restaurant -> restaurant.getId()).toList();
        var menus = products.findForCustomerCatalog(ids).stream()
                .collect(Collectors.groupingBy(product -> product.getCategory().getRestaurant().getId(),
                        Collectors.mapping(this::menuItem, Collectors.toList())));
        var now = Instant.now();
        return nearby.stream().map(restaurant -> {
            var delivery = restaurant.getDelivery();
            boolean open = eligibility.checkPostalCode(restaurant, postalCode, now) instanceof DeliveryEligibility.Eligible;
            var type = restaurant.getType();
            String cuisine = type != null && type.isActive() && type.getId() != DefaultsIds.DEFAULT_TYPE_ID
                    ? type.getName() : null;
            return new CustomerRestaurant(restaurant.getId(), restaurant.getName(), restaurant.getDescription(),
                    restaurant.getLocation(), cuisine, restaurant.getAvatar(), restaurant.getRating(),
                    open, delivery.getFee(), delivery.getLeadMinutes(),
                    menus.getOrDefault(restaurant.getId(), List.of()));
        }).sorted(Comparator.comparing(CustomerRestaurant::open).reversed()).toList();
    }

    private MenuItem menuItem(Product product) {
        var allergens = product.getAllergensList().stream().map(allergen -> allergen.getName()).sorted().toList();
        return new MenuItem(product.getId(), product.getName(), product.getDescription(),
                product.getCategory().getName(), product.getImage(), product.getPrice(), allergens);
    }
}
