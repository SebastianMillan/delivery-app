package com.deliverysl.luxurydelivery.catalog.dto;

import com.deliverysl.luxurydelivery.product.model.MenuStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.*;

import java.math.BigDecimal;
import java.util.List;

public final class CatalogManagement {
    private CatalogManagement() {}

    public record CreateRestaurant(@NotBlank @Size(max = 255) String name,
                                   @NotBlank @Size(max = 255) String type) {}

    public record CreatedRestaurant(String restaurantId, String defaultCategoryId) {}

    public record CreateDish(@NotBlank @Size(max = 255) String name,
                             @Size(max = 255) String description,
                             @NotNull @PositiveOrZero @Digits(integer = 12, fraction = 0) BigDecimal priceMinorUnits,
                             @NotNull @Pattern(regexp = "[1-9][0-9]{0,18}") String categoryId,
                             @NotNull @Size(max = 100) List<@NotNull @Pattern(regexp = "[1-9][0-9]{0,18}") String> allergenIds,
                             @Min(0) int calories,
                             @NotNull @Pattern(regexp = "TAPA|HALF|FULL|FAMILY") String portion) {}

    public record Publication(@NotNull @Pattern(regexp = "DRAFT|PUBLISHED|PAUSED|SOLD_OUT")
                              @Schema(implementation = MenuStatus.class) String status) {}

    public record Item(String productId, String name, String categoryId, boolean active,
                       MenuStatus status, List<String> allergens) {}

    public record ItemPage(List<Item> items, int page, int size, boolean hasNext) {}
}
