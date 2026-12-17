package com.deliverysl.luxurydelivery.catalog.service;

import com.deliverysl.luxurydelivery.allergen.model.Allergen;
import com.deliverysl.luxurydelivery.catalog.dto.CatalogEdit;
import com.deliverysl.luxurydelivery.category.model.Category;
import com.deliverysl.luxurydelivery.orderline.repository.OrderlineRepository;
import com.deliverysl.luxurydelivery.product.model.Drink;
import com.deliverysl.luxurydelivery.product.model.Food;
import com.deliverysl.luxurydelivery.product.model.Product;
import com.deliverysl.luxurydelivery.restaurant.model.Restaurant;
import com.deliverysl.luxurydelivery.type.model.Type;
import com.deliverysl.luxurydelivery.utils.ActivableEntity;
import com.deliverysl.luxurydelivery.utils.DefaultsIds;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
@RequiredArgsConstructor
public class AdminCatalogService {

    private final EntityManager entityManager;
    private final OrderlineRepository orderlineRepository;

    @Transactional(readOnly = true)
    public CatalogEdit findEditable(String section, long id) {
        return switch (find(section, id, LockModeType.NONE)) {
            case Product product -> productFields(product).build();
            case Category category -> CatalogEdit.builder()
                    .name(category.getName()).description(category.getDescription()).build();
            case Allergen allergen -> CatalogEdit.builder()
                    .name(allergen.getName()).description(allergen.getDescription()).image(allergen.getImage()).build();
            case Restaurant restaurant -> CatalogEdit.builder()
                    .name(restaurant.getName()).description(restaurant.getDescription()).image(restaurant.getAvatar())
                    .rating(restaurant.getRating()).location(restaurant.getLocation()).phone(restaurant.getPhone()).build();
            case Type type -> CatalogEdit.builder()
                    .name(type.getName()).description(type.getDescription()).build();
            default -> throw new IllegalStateException("Tipo de catálogo no soportado");
        };
    }

    @Transactional
    public void edit(String section, long id, CatalogEdit fields) {
        String name = fields.name().strip();
        switch (find(section, id, LockModeType.PESSIMISTIC_WRITE)) {
            case Product product -> {
                if (fields.price() == null) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Indica el precio del producto.");
                }
                product.setName(name);
                product.setDescription(fields.description());
                product.setImage(fields.image());
                product.setPrice(fields.price());
                if (product instanceof Food food && fields.calories() != null) {
                    food.setCalories(fields.calories());
                }
                if (product instanceof Drink drink) {
                    if (fields.drinkSize() != null) {
                        drink.setDrinkSize(fields.drinkSize());
                    }
                    if (fields.alcoholic() != null) {
                        drink.setAlcoholic(fields.alcoholic());
                    }
                }
            }
            case Category category -> {
                category.setName(name);
                category.setDescription(fields.description());
            }
            case Allergen allergen -> {
                allergen.setName(name);
                allergen.setDescription(fields.description());
                allergen.setImage(fields.image());
            }
            case Restaurant restaurant -> {
                restaurant.setName(name);
                restaurant.setDescription(fields.description());
                restaurant.setAvatar(fields.image());
                restaurant.setLocation(fields.location());
                restaurant.setPhone(fields.phone());
                if (fields.rating() != null) {
                    restaurant.setRating(fields.rating());
                }
            }
            case Type type -> {
                type.setName(name);
                type.setDescription(fields.description());
            }
            default -> throw new IllegalStateException("Tipo de catálogo no soportado");
        }
        entityManager.flush();
    }

    @Transactional
    public void deactivate(String section, long id) {
        find(section, id, LockModeType.PESSIMISTIC_WRITE).setActive(false);
    }

    @Transactional
    public void delete(String section, long id) {
        ActivableEntity entity = find(section, id, LockModeType.PESSIMISTIC_WRITE);
        boolean hasReferences = switch (entity) {
            case Product product -> orderlineRepository.existsByProductId(product.getId());
            case Category category -> !category.getProductList().isEmpty();
            case Allergen allergen -> !allergen.getProductList().isEmpty();
            case Restaurant restaurant -> !restaurant.getEmployeeList().isEmpty() || !restaurant.getCategoryList().isEmpty();
            case Type type -> !type.getRestaurantList().isEmpty();
            default -> throw new IllegalStateException("Tipo de catálogo no soportado");
        };
        if (hasReferences) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Este registro está en uso. Puedes desactivarlo para conservar sus relaciones.");
        }
        entityManager.remove(entity);
        entityManager.flush();
    }

    private ActivableEntity find(String section, long id, LockModeType lock) {
        Class<? extends ActivableEntity> model = switch (section) {
            case "product" -> Product.class;
            case "food" -> Food.class;
            case "drink" -> Drink.class;
            case "category" -> Category.class;
            case "allergen" -> Allergen.class;
            case "restaurant" -> Restaurant.class;
            case "type" -> Type.class;
            default -> throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Sección no encontrada.");
        };
        ActivableEntity entity = entityManager.find(model, id, lock);
        if (entity == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Registro no encontrado.");
        }
        if ((model == Restaurant.class && id == DefaultsIds.DEFAULT_RESTAURANT_ID)
                || (model == Type.class && id == DefaultsIds.DEFAULT_TYPE_ID)
                || (entity instanceof Category category && category.isNoCategory())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Este registro del sistema está protegido.");
        }
        return entity;
    }

    private CatalogEdit.CatalogEditBuilder productFields(Product product) {
        var fields = CatalogEdit.builder().name(product.getName()).description(product.getDescription())
                .image(product.getImage()).price(product.getPrice());
        if (product instanceof Food food) {
            fields.calories(food.getCalories());
        }
        if (product instanceof Drink drink) {
            fields.drinkSize(drink.getDrinkSize()).alcoholic(drink.isAlcoholic());
        }
        return fields;
    }
}
