package com.deliverysl.luxurydelivery.cart.service;

import com.deliverysl.luxurydelivery.cart.dto.CustomerCartDTO;
import com.deliverysl.luxurydelivery.cart.model.CustomerCart;
import com.deliverysl.luxurydelivery.cart.repository.CustomerCartRepository;
import com.deliverysl.luxurydelivery.order.dto.OrderCart;
import com.deliverysl.luxurydelivery.order.exception.OrderWorkflowException;
import com.deliverysl.luxurydelivery.product.model.Product;
import com.deliverysl.luxurydelivery.product.repository.ProductRepository;
import com.deliverysl.luxurydelivery.restaurant.model.Restaurant;
import com.deliverysl.luxurydelivery.user.model.Client;
import com.deliverysl.luxurydelivery.utils.DefaultsIds;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class CustomerCartService {

    private final CustomerCartRepository carts;
    private final ProductRepository products;
    private final EntityManager entityManager;

    @Transactional(readOnly = true)
    public CustomerCartDTO get(Client customer) {
        return carts.findById(customer.getId()).map(this::response).orElse(CustomerCartDTO.EMPTY);
    }

    @Transactional
    public CustomerCartDTO add(Client customer, CustomerCartDTO.AddItem item) {
        Client locked = lock(customer);
        CustomerCart cart = carts.findById(locked.getId()).orElse(null);
        if (cart != null && !cart.getRestaurantId().equals(item.restaurantId())) {
            throw conflict("cart.restaurant-mismatch", "Ya tienes productos de otro restaurante. Revisa tu carrito.");
        }
        requireAvailable(item.productId(), item.restaurantId());
        if (cart == null) {
            cart = new CustomerCart(locked, item.restaurantId());
        }

        int quantity = cart.getQuantities().getOrDefault(item.productId(), 0);
        if (quantity >= CustomerCartDTO.MAX_QUANTITY
                || (quantity == 0 && cart.getQuantities().size() >= CustomerCartDTO.MAX_PRODUCTS)) {
            throw conflict("cart.limit", "El carrito admite hasta 30 productos distintos y 25 unidades por producto.");
        }
        cart.changeQuantity(item.productId(), quantity + 1);
        if (cart.getId() == null) {
            entityManager.persist(cart);
        }
        return response(cart);
    }

    @Transactional
    public CustomerCartDTO change(Client customer, Long productId, CustomerCartDTO.ChangeQuantity request) {
        CustomerCart cart = requireRevision(lock(customer), request.revision());
        Integer previous = cart.getQuantities().get(productId);
        if (previous == null) {
            throw changed();
        }
        if (request.quantity() > previous) {
            requireAvailable(productId, cart.getRestaurantId());
        }
        cart.changeQuantity(productId, request.quantity());
        if (cart.getQuantities().isEmpty()) {
            carts.delete(cart);
            return CustomerCartDTO.EMPTY;
        }
        return response(cart);
    }

    @Transactional
    public void clear(Client customer, UUID revision) {
        carts.delete(requireRevision(lock(customer), revision));
    }

    @Transactional
    public void consume(Client lockedCustomer, UUID revision, OrderCart quotedCart) {
        CustomerCart cart = requireRevision(lockedCustomer, revision);
        if (!cart.getRestaurantId().equals(quotedCart.restaurantId())
                || quotedCart.items().size() != cart.getQuantities().size()
                || quotedCart.items().stream().map(OrderCart.Item::productId).distinct().count() != quotedCart.items().size()
                || quotedCart.items().stream().anyMatch(item ->
                        !item.quantity().equals(cart.getQuantities().get(item.productId())))) {
            throw changed();
        }
        carts.delete(cart);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void consumeIfCurrent(Client lockedCustomer, UUID revision) {
        carts.findById(lockedCustomer.getId()).filter(cart -> cart.getRevision().equals(revision))
                .ifPresent(carts::delete);
    }

    private Client lock(Client customer) {
        // The checkout locks the same customer row before consuming a revision.
        return entityManager.find(Client.class, customer.getId(), LockModeType.PESSIMISTIC_WRITE);
    }

    private CustomerCart requireRevision(Client customer, UUID revision) {
        return carts.findById(customer.getId()).filter(cart -> cart.getRevision().equals(revision))
                .orElseThrow(this::changed);
    }

    private void requireAvailable(Long productId, Long restaurantId) {
        var product = products.findById(productId).orElse(null);
        Restaurant restaurant = entityManager.find(Restaurant.class, restaurantId);
        if (restaurantId == DefaultsIds.DEFAULT_RESTAURANT_ID || restaurant == null || !restaurant.isActive()
                || restaurant.getDelivery() == null || product == null || !product.isOrderableAt(restaurantId)) {
            throw conflict("order.product-unavailable", "Ese producto ya no está disponible en este restaurante.");
        }
    }

    private CustomerCartDTO response(CustomerCart cart) {
        Restaurant restaurant = entityManager.find(Restaurant.class, cart.getRestaurantId());
        var catalog = products.findForQuote(cart.getQuantities().keySet()).stream()
                .collect(Collectors.toMap(Product::getId, Function.identity()));
        var items = cart.getQuantities().entrySet().stream().sorted(java.util.Map.Entry.comparingByKey()).map(entry -> {
            Product product = catalog.get(entry.getKey());
            boolean available = restaurant != null && restaurant.isActive() && restaurant.getDelivery() != null
                    && product != null && product.isOrderableAt(cart.getRestaurantId());
            BigDecimal price = available ? product.getPrice() : null;
            return new CustomerCartDTO.Item(entry.getKey(), product == null ? "Producto retirado" : product.getName(),
                    entry.getValue(), price, price == null ? null : price.multiply(BigDecimal.valueOf(entry.getValue())),
                    available);
        }).toList();
        BigDecimal subtotal = items.stream().filter(CustomerCartDTO.Item::available)
                .map(CustomerCartDTO.Item::subtotal).reduce(BigDecimal.ZERO, BigDecimal::add);
        var delivery = restaurant == null ? null : restaurant.getDelivery();
        return new CustomerCartDTO(cart.getRevision(), cart.getRestaurantId(), restaurant == null ? null : restaurant.getName(),
                delivery == null ? null : delivery.getPostalCode(), items, subtotal);
    }

    private OrderWorkflowException changed() {
        return conflict("cart.changed", "El carrito ha cambiado. Revísalo antes de continuar.");
    }

    private OrderWorkflowException conflict(String code, String message) {
        return new OrderWorkflowException(HttpStatus.CONFLICT, code, message);
    }
}
