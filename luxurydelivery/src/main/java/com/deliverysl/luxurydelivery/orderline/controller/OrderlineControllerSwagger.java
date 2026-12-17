package com.deliverysl.luxurydelivery.orderline.controller;

import com.deliverysl.luxurydelivery.orderline.dto.OrderlineDTO;
import com.deliverysl.luxurydelivery.user.model.User;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;

import java.util.List;

@Tag(name = "Líneas de pedido", description = "Consulta de las líneas confirmadas; no se modifican después de la compra")
public interface OrderlineControllerSwagger {

    @Operation(summary = "Consultar las líneas del pedido visible")
    List<OrderlineDTO> findAll(@Parameter(hidden = true) User actor, Long orderId);

    @Operation(summary = "Consultar las líneas activas del pedido visible")
    List<OrderlineDTO> findActive(@Parameter(hidden = true) User actor, Long orderId);

    @Operation(summary = "Consultar una línea del pedido visible")
    OrderlineDTO findById(@Parameter(hidden = true) User actor, Long orderId, Long lineId);
}
