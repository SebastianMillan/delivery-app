package com.deliverysl.luxurydelivery.catalog.dto;

import java.util.List;

public final class PublicCatalog {
    private PublicCatalog() {}

    public enum CoverageMode { APPROXIMATE_POSTAL_CODE, VERIFIED_ADDRESS }

    public enum DeliveryStatus { OPEN, CLOSED, PAUSED }

    public enum EmptyCode {
        NO_POSTAL_RESULTS("No hay restaurantes con carta publicada para este código postal. Prueba otro código postal."),
        NO_ADDRESS_RESULTS("No hay restaurantes que estén repartiendo en esta dirección. Prueba otra dirección o vuelve más tarde."),
        NO_FILTER_RESULTS("No hay resultados con esta búsqueda y filtros. Prueba quitando algún filtro."),
        EMPTY_MENU("Esta sede no tiene platos disponibles en su carta. Vuelve al listado para ver otras sedes."),
        DELIVERY_UNAVAILABLE("Esta sede no está sirviendo pedidos en este momento. Elige otra sede o vuelve más tarde."),
        PAGE_OUT_OF_RANGE("Esta página ya no tiene resultados. Vuelve a la primera página.");

        private final String message;

        EmptyCode(String message) {
            this.message = message;
        }

        public EmptyState state() {
            return new EmptyState(this, message);
        }
    }

    public record EmptyState(EmptyCode code, String message) {}

    public record RestaurantSummary(
            String restaurantId, String name, String description, String location, String image,
            String typeId, String cuisine, double rating, DeliveryStatus deliveryStatus,
            Long deliveryFeeMinor, Integer leadMinutes
    ) {}

    public record MenuItem(
            String productId, String name, String description, String categoryId, String category,
            String image, long priceMinor, List<String> allergens
    ) {}

    public record RestaurantPage(
            CoverageMode coverageMode, String currency, List<RestaurantSummary> items, int page, int size,
            boolean hasNext, EmptyState emptyState
    ) {}

    public record MenuPage(
            CoverageMode coverageMode, String currency, RestaurantSummary restaurant, List<MenuItem> items,
            int page, int size, boolean hasNext, EmptyState emptyState
    ) {}
}
