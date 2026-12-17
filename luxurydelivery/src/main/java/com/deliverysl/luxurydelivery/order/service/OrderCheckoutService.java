package com.deliverysl.luxurydelivery.order.service;

import com.deliverysl.luxurydelivery.cart.service.CustomerCartService;
import com.deliverysl.luxurydelivery.order.dto.CreateOrderDTO;
import com.deliverysl.luxurydelivery.order.dto.DeliverySettingsDTO;
import com.deliverysl.luxurydelivery.order.dto.OrderCart;
import com.deliverysl.luxurydelivery.order.dto.OrderQuote;
import com.deliverysl.luxurydelivery.order.exception.OrderWorkflowException;
import com.deliverysl.luxurydelivery.order.model.Order;
import com.deliverysl.luxurydelivery.order.model.OrderAction;
import com.deliverysl.luxurydelivery.order.model.OrderEvent;
import com.deliverysl.luxurydelivery.order.model.PaymentStatus;
import com.deliverysl.luxurydelivery.order.model.StateOrder;
import com.deliverysl.luxurydelivery.order.repository.OrderRepository;
import com.deliverysl.luxurydelivery.orderline.model.Orderline;
import com.deliverysl.luxurydelivery.product.model.Product;
import com.deliverysl.luxurydelivery.product.repository.ProductRepository;
import com.deliverysl.luxurydelivery.restaurant.model.Restaurant;
import com.deliverysl.luxurydelivery.restaurant.model.RestaurantDelivery;
import com.deliverysl.luxurydelivery.user.model.Client;
import com.deliverysl.luxurydelivery.user.model.User;
import com.deliverysl.luxurydelivery.user.model.UserRole;
import com.deliverysl.luxurydelivery.utils.DefaultsIds;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class OrderCheckoutService {

    private static final String CURRENCY = "EUR";
    private static final BigDecimal MAX_STORED_TOTAL = new BigDecimal("99999999999999999.99");

    private final OrderRepository orders;
    private final ProductRepository products;
    private final CustomerCartService carts;
    private final EntityManager entityManager;
    private final ObjectMapper json;

    @Value("${app.orders.simulated-payment:false}")
    private boolean simulatedPayment;

    public record CheckoutResult(Long orderId, boolean created) {}

    @Transactional(readOnly = true)
    public OrderQuote quote(User actor, OrderCart cart) {
        requireCustomer(actor);
        return quote(cart, findRestaurant(cart.restaurantId(), LockModeType.NONE), Instant.now());
    }

    @Transactional
    public CheckoutResult create(User actor, CreateOrderDTO request) {
        return create(actor, request, false);
    }

    @Transactional
    public CheckoutResult createFromCart(User actor, CreateOrderDTO request) {
        return create(actor, request, true);
    }

    private CheckoutResult create(User actor, CreateOrderDTO request, boolean fromCart) {
        Client customer = requireCustomer(actor);
        // Serialize checkouts for this customer so retries can see the committed result.
        Client lockedCustomer = entityManager.find(Client.class, customer.getId(), LockModeType.PESSIMISTIC_WRITE);
        String fingerprint = fingerprint(request);
        var existing = orders.findByClientIdAndCheckoutId(customer.getId(), request.requestId());
        if (existing.isPresent()) {
            Order order = existing.get();
            if (!fingerprint.equals(order.getCheckoutFingerprint())) {
                throw new OrderWorkflowException(HttpStatus.CONFLICT, "order.request-id-reused",
                        "Ya se usó ese identificador para un pedido con otros datos.");
            }
            return new CheckoutResult(order.getId(), false);
        }
        if (!simulatedPayment) {
            throw new OrderWorkflowException(HttpStatus.SERVICE_UNAVAILABLE, "order.payment-unavailable",
                    "El cobro de pedidos no está habilitado en este entorno.");
        }

        OrderCart cart = request.cart();
        if (fromCart) {
            carts.consume(lockedCustomer, request.requestId(), cart);
        }
        Restaurant restaurant = findRestaurant(cart.restaurantId(), LockModeType.PESSIMISTIC_READ);
        Instant now = Instant.now();
        OrderQuote quote = quote(cart, restaurant, now);
        if (!quote.quoteKey().equals(request.quoteKey())) {
            throw new OrderWorkflowException(HttpStatus.CONFLICT, "order.quote-changed",
                    "La carta o la tarifa han cambiado. Revisa el pedido y vuelve a confirmar.");
        }

        var address = cart.deliveryAddress();
        Order order = Order.builder()
                .client(lockedCustomer)
                .restaurant(restaurant)
                .stateOrder(StateOrder.PENDING)
                .paymentStatus(PaymentStatus.AUTHORIZED)
                .checkoutId(request.requestId())
                .checkoutFingerprint(fingerprint)
                .createDate(now)
                .acceptBy(now.plus(10, ChronoUnit.MINUTES))
                .estimatedFrom(quote.estimatedFrom())
                .estimatedUntil(quote.estimatedUntil())
                .pickupAddress(restaurant.getDelivery().getPickupAddress())
                .deliveryStreet(address.street())
                .deliveryCity(address.city())
                .deliveryPostalCode(address.postalCode())
                .deliveryInstructions(address.instructions())
                .preparationNote(cart.preparationNote())
                .subtotal(quote.subtotal())
                .deliveryFee(quote.deliveryFee())
                .total(quote.total())
                .currency(quote.currency())
                .build();
        for (OrderQuote.Item item : quote.items()) {
            order.addOrderline(Orderline.builder()
                    .product(products.getReferenceById(item.productId()))
                    .productName(item.name())
                    .quantity(item.quantity())
                    .unitPrice(item.unitPrice())
                    .subtotal(item.subtotal())
                    .allergenNames(new ArrayList<>(item.allergens()))
                    .build());
        }
        order.addEvent(OrderEvent.builder().action(OrderAction.CREATED)
                .stateAfter(StateOrder.PENDING).paymentAfter(PaymentStatus.AUTHORIZED)
                .actorId(customer.getId()).actorRole(UserRole.CLIENT).occurredAt(now).build());
        return new CheckoutResult(orders.save(order).getId(), true);
    }

    @Transactional(readOnly = true)
    public DeliverySettingsDTO deliverySettings(User actor, Long restaurantId) {
        requireAdmin(actor);
        var delivery = findRestaurant(restaurantId, LockModeType.NONE).getDelivery();
        if (delivery == null) {
            throw new OrderWorkflowException(HttpStatus.NOT_FOUND, "order.delivery-settings-not-found",
                    "El restaurante aún no tiene configurado el reparto.");
        }
        return new DeliverySettingsDTO(delivery.getAcceptingOrders(), delivery.getPostalCode(),
                delivery.getPickupAddress(), delivery.getOpensAt(), delivery.getClosesAt(), delivery.getFee(),
                delivery.getLeadMinutes());
    }

    @Transactional
    public void editDeliverySettings(User actor, Long restaurantId, DeliverySettingsDTO settings) {
        requireAdmin(actor);
        Restaurant restaurant = findRestaurant(restaurantId, LockModeType.PESSIMISTIC_WRITE);
        restaurant.setDelivery(new RestaurantDelivery(settings.acceptingOrders(), settings.postalCode(),
                settings.pickupAddress(), settings.opensAt(), settings.closesAt(), settings.fee(), settings.leadMinutes()));
    }

    private OrderQuote quote(OrderCart cart, Restaurant restaurant, Instant now) {
        var delivery = restaurant.getDelivery();
        if (!restaurant.isActive() || delivery == null
                || !delivery.isOpenAt(now.atZone(RestaurantDelivery.ZONE).toLocalTime())) {
            throw new OrderWorkflowException(HttpStatus.CONFLICT, "order.restaurant-closed",
                    "El restaurante no admite pedidos a domicilio en este momento.");
        }
        if (!delivery.getPostalCode().equals(cart.deliveryAddress().postalCode())) {
            throw new OrderWorkflowException(HttpStatus.UNPROCESSABLE_ENTITY, "order.outside-delivery-area",
                    "El restaurante no reparte en ese código postal.");
        }

        var ids = new HashSet<Long>();
        for (OrderCart.Item item : cart.items()) {
            if (!ids.add(item.productId())) {
                throw new OrderWorkflowException(HttpStatus.BAD_REQUEST, "order.duplicate-product",
                        "Indica cada producto una sola vez con su cantidad total.");
            }
        }
        Map<Long, Product> byId = products.findForQuote(ids).stream()
                .collect(Collectors.toMap(Product::getId, product -> product));
        var lines = new ArrayList<OrderQuote.Item>();
        for (OrderCart.Item item : cart.items()) {
            Product product = byId.get(item.productId());
            if (product == null || !product.isOrderableAt(restaurant.getId())) {
                throw new OrderWorkflowException(HttpStatus.CONFLICT, "order.product-unavailable",
                        "Uno de los productos no está disponible en este restaurante.");
            }
            var allergens = product.getAllergensList().stream().map(allergen -> allergen.getName()).sorted().toList();
            lines.add(new OrderQuote.Item(product.getId(), product.getName(), item.quantity(), product.getPrice(),
                    product.getPrice().multiply(BigDecimal.valueOf(item.quantity())), allergens));
        }

        BigDecimal subtotal = lines.stream().map(OrderQuote.Item::subtotal).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal fee = delivery.getFee();
        BigDecimal total = subtotal.add(fee);
        if (total.compareTo(MAX_STORED_TOTAL) > 0) {
            throw new OrderWorkflowException(HttpStatus.CONFLICT, "order.total-out-of-range",
                    "El importe de la cesta excede el máximo admitido.");
        }
        Instant estimatedFrom = now.plus(delivery.getLeadMinutes(), ChronoUnit.MINUTES);
        // shortcut: fixed delivery window for the pilot, adjust it when preparation and transit data are available.
        Instant estimatedUntil = estimatedFrom.plus(15, ChronoUnit.MINUTES);
        String key = fingerprint(List.of(cart, lines, fee, delivery.getLeadMinutes(), delivery.getPickupAddress()));
        return new OrderQuote(key, lines, subtotal, fee, total, CURRENCY, estimatedFrom, estimatedUntil);
    }

    private Client requireCustomer(User actor) {
        if (actor instanceof Client client && actor.getRoles().contains(UserRole.CLIENT)) {
            return client;
        }
        throw new OrderWorkflowException(HttpStatus.FORBIDDEN, "order.client-required",
                "La operación requiere una cuenta de cliente.");
    }

    private Restaurant findRestaurant(long restaurantId, LockModeType lock) {
        if (restaurantId == DefaultsIds.DEFAULT_RESTAURANT_ID) {
            throw new OrderWorkflowException(HttpStatus.FORBIDDEN, "order.protected-restaurant",
                    "El restaurante del sistema no admite pedidos.");
        }
        Restaurant restaurant = entityManager.find(Restaurant.class, restaurantId, lock);
        if (restaurant == null) {
            throw new OrderWorkflowException(HttpStatus.NOT_FOUND, "order.restaurant-not-found",
                    "No se ha encontrado el restaurante.");
        }
        return restaurant;
    }

    private void requireAdmin(User actor) {
        if (actor == null || !actor.getRoles().contains(UserRole.ADMIN)) {
            throw new OrderWorkflowException(HttpStatus.FORBIDDEN, "order.admin-required",
                    "La operación requiere una cuenta de administración.");
        }
    }

    private String fingerprint(Object value) {
        try {
            byte[] data = json.valueToTree(value).toString().getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 no disponible", ex);
        }
    }
}
