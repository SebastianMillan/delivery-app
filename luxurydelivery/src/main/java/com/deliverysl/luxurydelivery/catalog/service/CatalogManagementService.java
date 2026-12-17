package com.deliverysl.luxurydelivery.catalog.service;

import com.deliverysl.luxurydelivery.allergen.model.Allergen;
import com.deliverysl.luxurydelivery.allergen.repository.AllergenRepository;
import com.deliverysl.luxurydelivery.catalog.dto.CatalogManagement.*;
import com.deliverysl.luxurydelivery.catalog.model.CatalogAudit;
import com.deliverysl.luxurydelivery.category.repository.CategoryRepository;
import com.deliverysl.luxurydelivery.product.exception.ProductNotFoundException;
import com.deliverysl.luxurydelivery.product.model.Food;
import com.deliverysl.luxurydelivery.product.model.FoodPortion;
import com.deliverysl.luxurydelivery.product.model.MenuStatus;
import com.deliverysl.luxurydelivery.product.model.Product;
import com.deliverysl.luxurydelivery.product.repository.ProductRepository;
import com.deliverysl.luxurydelivery.restaurant.dto.CreateRestaurandDTO;
import com.deliverysl.luxurydelivery.restaurant.exception.RestaurantNotFoundException;
import com.deliverysl.luxurydelivery.restaurant.model.Restaurant;
import com.deliverysl.luxurydelivery.restaurant.service.RestaurantService;
import com.deliverysl.luxurydelivery.user.repository.UserRepository;
import com.deliverysl.luxurydelivery.user.service.AccessScopeService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.Objects;

import static com.deliverysl.luxurydelivery.catalog.model.CatalogAudit.Action.*;
import static com.deliverysl.luxurydelivery.user.model.AccessPermission.CATALOG_ADMIN;
import static com.deliverysl.luxurydelivery.user.model.AccessPermission.PLATFORM_ADMIN;
import static com.deliverysl.luxurydelivery.utils.DefaultsIds.DEFAULT_RESTAURANT_ID;

@Service
@RequiredArgsConstructor
@Transactional
public class CatalogManagementService {
    private final AccessScopeService access;
    private final UserRepository users;
    private final RestaurantService restaurants;
    private final ProductRepository products;
    private final CategoryRepository categories;
    private final AllergenRepository allergens;
    private final EntityManager entities;

    @Transactional(readOnly = true)
    public ItemPage list(Long actorId, Long restaurantId, String search, int page, int size) {
        requireCatalogAccess(actorId, restaurantId);
        var pageable = PageRequest.of(page, size, Sort.by("name", "id"));
        var items = search.isBlank()
                ? products.findByCategoryRestaurantId(restaurantId, pageable)
                : products.findByCategoryRestaurantIdAndNameContainingIgnoreCase(restaurantId, search.strip(), pageable);
        return new ItemPage(items.map(this::item).getContent(), page, size, items.hasNext());
    }

    public Item createDish(Long actorId, Long restaurantId, CreateDish fields) {
        lockCatalog(actorId, restaurantId);
        var category = categories.findByIdAndRestaurantIdAndActiveTrue(parseId(fields.categoryId()), restaurantId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "La categoría no está disponible en esta sede."));
        var allergenIds = fields.allergenIds().stream().distinct().map(CatalogManagementService::parseId).toList();
        var selectedAllergens = allergens.findAllById(allergenIds);
        if (selectedAllergens.size() != allergenIds.size() || selectedAllergens.stream().anyMatch(a -> !a.isActive())) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "Selecciona alérgenos activos.");
        }
        var dish = products.save(Food.builder().name(fields.name().strip()).description(fields.description())
                .price(fields.priceMinorUnits().movePointLeft(2)).category(category)
                .allergensList(selectedAllergens).calories(fields.calories()).foodPortion(FoodPortion.valueOf(fields.portion()))
                .menuStatus(MenuStatus.DRAFT).build());
        entities.persist(new CatalogAudit(CREATED_PRODUCT, actorId, restaurantId, dish.getId(), null, MenuStatus.DRAFT));
        return item(dish);
    }

    public Item updatePublication(Long actorId, Long restaurantId, Long productId, MenuStatus next) {
        lockCatalog(actorId, restaurantId);
        var product = products.findByIdAndCategoryRestaurantId(productId, restaurantId)
                .orElseThrow(() -> new ProductNotFoundException(productId));
        if (next == MenuStatus.PUBLISHED && (!product.isActive() || !product.getCategory().isActive()
                || product.getPrice() == null || product.getPrice().signum() < 0)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "El producto no está listo para publicarse.");
        }
        var previous = product.getMenuStatus();
        if (previous != next) {
            product.setMenuStatus(next);
            entities.persist(new CatalogAudit(CHANGED_MENU_STATUS, actorId, restaurantId, productId, previous, next));
        }
        return item(product);
    }

    public CreatedRestaurant createRestaurant(Long actorId, CreateRestaurant fields) {
        requirePlatform(actorId);
        var restaurant = restaurants.create(new CreateRestaurandDTO(fields.name().strip(), null, 0, fields.type().strip()));
        var category = restaurant.getCategoryList().getFirst();
        entities.persist(new CatalogAudit(CREATED_RESTAURANT, actorId, restaurant.getId(), null, null, null));
        return new CreatedRestaurant(restaurant.getId().toString(), category.getId().toString());
    }

    public void deactivateRestaurant(Long actorId, Long restaurantId) {
        requirePlatform(actorId);
        var restaurant = lockRestaurant(restaurantId);
        if (restaurant.isActive()) {
            restaurant.setActive(false);
            entities.persist(new CatalogAudit(DEACTIVATED_RESTAURANT, actorId, restaurantId, null, null, null));
        }
    }

    private void requirePlatform(Long actorId) {
        lockActor(actorId);
        if (!access.permitsGlobally(actorId, PLATFORM_ADMIN)) {
            throw new AccessDeniedException("Se requiere administración de plataforma.");
        }
    }

    private void requireCatalogAccess(Long actorId, Long restaurantId) {
        var scope = access.resolve(actorId);
        if (scope.memberships().stream().noneMatch(m -> m.permissions().contains(CATALOG_ADMIN))) {
            throw new AccessDeniedException("Se requiere administración de catálogo.");
        }
        if (restaurantId == DEFAULT_RESTAURANT_ID || !scope.permitsAt(restaurantId, CATALOG_ADMIN)) {
            throw new RestaurantNotFoundException(restaurantId);
        }
    }

    private void lockCatalog(Long actorId, Long restaurantId) {
        lockActor(actorId);
        requireCatalogAccess(actorId, restaurantId);
        if (!lockRestaurant(restaurantId).isActive()) {
            throw new RestaurantNotFoundException(restaurantId);
        }
    }

    private void lockActor(Long actorId) {
        // Serializa las escrituras con las revocaciones de membresía de AUTH-01.
        users.lockIdentity(actorId).orElseThrow(() -> new AccessDeniedException("La cuenta no existe."));
    }

    private Restaurant lockRestaurant(Long restaurantId) {
        if (restaurantId == DEFAULT_RESTAURANT_ID) {
            throw new RestaurantNotFoundException(restaurantId);
        }
        var restaurant = entities.find(Restaurant.class, restaurantId, LockModeType.PESSIMISTIC_WRITE);
        if (restaurant == null) {
            throw new RestaurantNotFoundException(restaurantId);
        }
        return restaurant;
    }

    private Item item(Product product) {
        return new Item(product.getId().toString(), product.getName(), product.getCategory().getId().toString(),
                product.isActive(), product.getMenuStatus(),
                product.getAllergensList().stream().map(Allergen::getName).filter(Objects::nonNull).sorted().toList());
    }

    private static Long parseId(String id) {
        try {
            return Long.valueOf(id);
        } catch (NumberFormatException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "El identificador no es válido.");
        }
    }
}
