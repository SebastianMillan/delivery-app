package com.deliverysl.luxurydelivery.orderline.controller;

import com.deliverysl.luxurydelivery.order.service.OrderService;
import com.deliverysl.luxurydelivery.orderline.dto.OrderlineDTO;
import com.deliverysl.luxurydelivery.orderline.exception.OrderlineNotFoundException;
import com.deliverysl.luxurydelivery.user.model.User;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/orders/{orderId:[0-9]+}/orderline")
@SecurityRequirement(name = "bearerAuth")
@RequiredArgsConstructor
public class OrderlineController implements OrderlineControllerSwagger {

    private final OrderService orders;

    @Override
    @GetMapping
    public List<OrderlineDTO> findAll(@AuthenticationPrincipal User actor, @PathVariable Long orderId) {
        return orders.get(actor, orderId).orderlineDTOList();
    }

    @Override
    @GetMapping("/enable")
    public List<OrderlineDTO> findActive(@AuthenticationPrincipal User actor, @PathVariable Long orderId) {
        return findAll(actor, orderId).stream().filter(OrderlineDTO::active).toList();
    }

    @Override
    @GetMapping("/{lineId:[0-9]+}")
    public OrderlineDTO findById(@AuthenticationPrincipal User actor, @PathVariable Long orderId, @PathVariable Long lineId) {
        return findAll(actor, orderId).stream().filter(line -> lineId.equals(line.id())).findFirst()
                .orElseThrow(() -> new OrderlineNotFoundException(lineId));
    }
}
