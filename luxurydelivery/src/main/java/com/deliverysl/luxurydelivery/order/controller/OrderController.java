package com.deliverysl.luxurydelivery.order.controller;

import com.deliverysl.luxurydelivery.order.dto.CreateOrderDTO;
import com.deliverysl.luxurydelivery.order.dto.DeliverySettingsDTO;
import com.deliverysl.luxurydelivery.order.dto.OrderCart;
import com.deliverysl.luxurydelivery.order.dto.OrderCommand;
import com.deliverysl.luxurydelivery.order.dto.OrderDTO;
import com.deliverysl.luxurydelivery.order.dto.OrderQuote;
import com.deliverysl.luxurydelivery.order.model.StateOrder;
import com.deliverysl.luxurydelivery.order.service.OrderCheckoutService;
import com.deliverysl.luxurydelivery.order.service.OrderService;
import com.deliverysl.luxurydelivery.user.model.User;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import lombok.RequiredArgsConstructor;
import org.springframework.data.web.PagedModel;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.util.List;

@RestController
@RequestMapping("/orders")
@SecurityRequirement(name = "bearerAuth")
@RequiredArgsConstructor
public class OrderController implements OrderControllerSwagger {

    private final OrderService orders;
    private final OrderCheckoutService checkout;

    @Override
    @PostMapping("/quote")
    public OrderQuote quote(@AuthenticationPrincipal User actor, @RequestBody OrderCart cart) {
        return checkout.quote(actor, cart);
    }

    @Override
    @PostMapping
    public ResponseEntity<OrderDTO> create(@AuthenticationPrincipal User actor, @RequestBody CreateOrderDTO request) {
        return checkoutResponse(actor, checkout.create(actor, request));
    }

    @Override
    @PostMapping("/from-cart")
    public ResponseEntity<OrderDTO> createFromCart(@AuthenticationPrincipal User actor, @RequestBody CreateOrderDTO request) {
        return checkoutResponse(actor, checkout.createFromCart(actor, request));
    }

    private ResponseEntity<OrderDTO> checkoutResponse(User actor, OrderCheckoutService.CheckoutResult result) {
        OrderDTO order = orders.get(actor, result.orderId());
        if (!result.created()) {
            return ResponseEntity.ok(order);
        }
        var location = ServletUriComponentsBuilder.fromCurrentContextPath()
                .path("/orders/{id}").buildAndExpand(result.orderId()).toUri();
        return ResponseEntity.created(location).body(order);
    }

    @Override
    @GetMapping
    public PagedModel<OrderDTO.Summary> findAll(@AuthenticationPrincipal User actor,
                                               @RequestParam(required = false) StateOrder state,
                                               @RequestParam(defaultValue = "0") int page,
                                               @RequestParam(defaultValue = "20") int size) {
        return new PagedModel<>(orders.list(actor, state, false, page, size));
    }

    @Override
    @GetMapping("/enable")
    public PagedModel<OrderDTO.Summary> findActive(@AuthenticationPrincipal User actor,
                                                  @RequestParam(required = false) StateOrder state,
                                                  @RequestParam(defaultValue = "0") int page,
                                                  @RequestParam(defaultValue = "20") int size) {
        return new PagedModel<>(orders.list(actor, state, true, page, size));
    }

    @Override
    @GetMapping("/current")
    public ResponseEntity<OrderDTO.Summary> findCurrent(@AuthenticationPrincipal User actor) {
        return orders.currentForCustomer(actor).map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.noContent().build());
    }

    @Override
    @GetMapping("/{id:[0-9]+}")
    public OrderDTO findById(@AuthenticationPrincipal User actor, @PathVariable Long id) {
        return orders.get(actor, id);
    }

    @Override
    @PostMapping("/{id:[0-9]+}/actions")
    public OrderDTO act(@AuthenticationPrincipal User actor, @PathVariable Long id, @RequestBody OrderCommand command) {
        return orders.act(actor, id, command);
    }

    @Override
    @GetMapping("/riders")
    public List<OrderDTO.DispatchRider> dispatchRiders(@AuthenticationPrincipal User actor) {
        return orders.dispatchRiders(actor);
    }

    @Override
    @GetMapping("/restaurants/{id:[0-9]+}/delivery-settings")
    public DeliverySettingsDTO deliverySettings(@AuthenticationPrincipal User actor, @PathVariable Long id) {
        return checkout.deliverySettings(actor, id);
    }

    @Override
    @PutMapping("/restaurants/{id:[0-9]+}/delivery-settings")
    public ResponseEntity<Void> editDeliverySettings(@AuthenticationPrincipal User actor, @PathVariable Long id,
                                                     @RequestBody DeliverySettingsDTO settings) {
        checkout.editDeliverySettings(actor, id, settings);
        return ResponseEntity.noContent().build();
    }
}
