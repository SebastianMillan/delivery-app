package com.deliverysl.luxurydelivery.order.service;

import com.deliverysl.luxurydelivery.cart.model.CustomerCart;
import com.deliverysl.luxurydelivery.coverage.model.DeliveryTariff;
import com.deliverysl.luxurydelivery.coverage.service.DeliveryEligibility.Eligible;
import com.deliverysl.luxurydelivery.coverage.service.DeliveryEligibility.Ineligible;
import com.deliverysl.luxurydelivery.coverage.service.VerifiedDeliveryCoverage;
import com.deliverysl.luxurydelivery.geo.service.VerifiedAddressResolver;
import com.deliverysl.luxurydelivery.geo.service.VerifiedAddressResolver.VerifiedAddress;
import com.deliverysl.luxurydelivery.order.dto.CheckoutDTO.Totals;
import com.deliverysl.luxurydelivery.order.exception.OrderWorkflowException;
import com.deliverysl.luxurydelivery.order.model.CheckoutQuote.Line;
import com.deliverysl.luxurydelivery.order.model.CheckoutQuote.Snapshot;
import com.deliverysl.luxurydelivery.product.model.Drink;
import com.deliverysl.luxurydelivery.product.model.Food;
import com.deliverysl.luxurydelivery.product.model.Product;
import com.deliverysl.luxurydelivery.product.repository.ProductRepository;
import com.deliverysl.luxurydelivery.restaurant.model.Restaurant;
import com.deliverysl.luxurydelivery.restaurant.repository.RestaurantRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
class CheckoutPricing {
    private static final long MAX_MINOR = 9_007_199_254_740_991L;

    private final ProductRepository products;
    private final RestaurantRepository restaurants;
    private final ObjectProvider<VerifiedAddressResolver> addresses;
    private final ObjectProvider<VerifiedDeliveryCoverage> coverage;
    private final JdbcClient jdbc;

    record Price(Snapshot snapshot, Eligible delivery) {}

    Price price(CustomerCart cart, UUID addressId, Instant now) {
        var addresses = this.addresses.getIfAvailable();
        var coverage = this.coverage.getIfAvailable();
        if (addresses == null || coverage == null) {
            throw new OrderWorkflowException(HttpStatus.SERVICE_UNAVAILABLE, "checkout.verification-unavailable",
                    "La verificación de direcciones y cobertura no está disponible.");
        }
        VerifiedAddress address = addresses.resolve(addressId, cart.getId()).orElseThrow(() ->
                new OrderWorkflowException(HttpStatus.NOT_FOUND, "checkout.address-not-found",
                        "No se ha encontrado la dirección verificada."));
        Long restaurantId = cart.getRestaurantId();
        List<Product> catalog = products.findForQuote(cart.getQuantities().keySet());
        if (catalog.isEmpty() || catalog.size() != cart.getQuantities().size()
                || catalog.stream().anyMatch(product -> !product.isOrderableAt(restaurantId))) {
            throw new OrderWorkflowException(HttpStatus.CONFLICT, "order.product-unavailable",
                    "Uno de los productos no está disponible en este restaurante.");
        }

        BigDecimal subtotal = BigDecimal.ZERO;
        var lines = new ArrayList<Line>();
        for (Product product : catalog.stream().sorted(Comparator.comparing(Product::getId)).toList()) {
            int quantity = cart.getQuantities().get(product.getId());
            BigDecimal lineSubtotal = product.getPrice().multiply(BigDecimal.valueOf(quantity));
            subtotal = subtotal.add(lineSubtotal);
            String variant = switch (product) {
                case Food food -> food.getFoodPortion() == null ? null : food.getFoodPortion().name();
                case Drink drink -> drink.getDrinkSize() == null ? null : drink.getDrinkSize().name();
                default -> null;
            };
            lines.add(new Line(product.getId(), product.getName(), product.getDescription(), variant, quantity,
                    minor(product.getPrice()), minor(lineSubtotal),
                    product.getAllergensList().stream().map(allergen -> allergen.getName()).sorted().toList()));
        }

        Eligible delivery = switch (coverage.checkForQuote(restaurantId, address.point(), now, subtotal)) {
            case Eligible eligible -> eligible;
            case Ineligible ineligible -> throw switch (ineligible.reason()) {
                case OUTSIDE_ZONE -> notEligible("coverage.outside-zone", "El restaurante no reparte en esa dirección.");
                case BELOW_MINIMUM -> notEligible("coverage.below-minimum", "El subtotal no alcanza el mínimo de reparto.");
                case CLOSED -> notEligible("coverage.closed", "El restaurante está fuera del horario de reparto.");
                case PAUSED -> notEligible("coverage.paused", "El restaurante ha pausado el reparto.");
            };
        };
        var tariff = delivery.tariff();
        Restaurant restaurant = restaurants.findById(restaurantId).orElseThrow();
        // shortcut: the demo catalogue has no configured tax breakdown; supply it before real checkout.
        var totals = new Totals("EUR", minor(subtotal), minor(tariff.fee()), 0, minor(subtotal.add(tariff.fee())));
        String pickup = restaurant.getDelivery() == null ? null : restaurant.getDelivery().getPickupAddress();
        return new Price(new Snapshot(address, pickup, List.copyOf(lines), totals,
                zoneVersion(restaurantId, address, tariff), minor(tariff.minimumSubtotal()), tariff.leadMinutes()),
                delivery);
    }

    private String zoneVersion(Long restaurantId, VerifiedAddress address, DeliveryTariff tariff) {
        // shortcut: read the winning zone's version separately until CAT-02 carries it in Eligible.
        return jdbc.sql("""
                SELECT concat_ws(':', id, priority, md5(public.ST_AsEWKB(area)))
                FROM (
                    SELECT id, priority, area, fee, minimum_subtotal, lead_minutes
                    FROM delivery.delivery_zone
                    WHERE restaurant_id = :restaurantId
                      AND public.ST_Covers(area, public.ST_SetSRID(public.ST_MakePoint(:longitude, :latitude), 4326))
                    ORDER BY priority DESC, id ASC
                    LIMIT 1
                ) winner
                WHERE fee = :fee AND minimum_subtotal = :minimum AND lead_minutes = :leadMinutes
                """)
                .param("restaurantId", restaurantId)
                .param("longitude", address.point().longitude())
                .param("latitude", address.point().latitude())
                .param("fee", tariff.fee())
                .param("minimum", tariff.minimumSubtotal())
                .param("leadMinutes", tariff.leadMinutes())
                .query(String.class).optional().orElseThrow(() ->
                        new OrderWorkflowException(HttpStatus.CONFLICT, "quote.changed", "La zona de reparto ha cambiado."));
    }

    private long minor(BigDecimal amount) {
        try {
            long units = amount.movePointRight(2).longValueExact();
            if (units >= 0 && units <= MAX_MINOR) {
                return units;
            }
        } catch (ArithmeticException ignored) {
            // Fractional cents and overflows cannot be charged exactly.
        }
        throw notEligible("quote.amount-out-of-range", "El importe no se puede expresar en céntimos exactos.");
    }

    private OrderWorkflowException notEligible(String code, String message) {
        return new OrderWorkflowException(HttpStatus.UNPROCESSABLE_ENTITY, code, message);
    }
}
