package com.deliverysl.luxurydelivery.order.controller;

import com.deliverysl.luxurydelivery.order.dto.CreateOrderDTO;
import com.deliverysl.luxurydelivery.order.dto.DeliverySettingsDTO;
import com.deliverysl.luxurydelivery.order.dto.OrderCart;
import com.deliverysl.luxurydelivery.order.dto.OrderCommand;
import com.deliverysl.luxurydelivery.order.dto.OrderDTO;
import com.deliverysl.luxurydelivery.order.dto.OrderQuote;
import com.deliverysl.luxurydelivery.order.model.StateOrder;
import com.deliverysl.luxurydelivery.user.model.User;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.data.web.PagedModel;
import org.springframework.http.ResponseEntity;

import java.util.List;

@Tag(name = "Pedidos", description = "Compra, cocina, despacho, recogida y entrega")
public interface OrderControllerSwagger {

    @Operation(summary = "Validar una cesta y cotizar el pedido", description = "Requiere una cuenta de cliente.")
    @ApiResponse(responseCode = "200")
    @ApiResponse(responseCode = "409", description = "Carta, disponibilidad u horario incompatible")
    @ApiResponse(responseCode = "422", description = "Dirección fuera de cobertura")
    OrderQuote quote(@Parameter(hidden = true) User actor, @Valid OrderCart cart);

    @Operation(summary = "Confirmar una cotización",
            description = "Reenvía el mismo requestId y los mismos datos si se interrumpe la conexión. El cobro de demo es simulado.")
    @ApiResponse(responseCode = "201", description = "Pedido creado")
    @ApiResponse(responseCode = "200", description = "Pedido ya creado con esa petición")
    @ApiResponse(responseCode = "409", description = "Cotización modificada o identificador reutilizado con otros datos")
    @ApiResponse(responseCode = "503", description = "Cobro no disponible en el entorno")
    ResponseEntity<OrderDTO> create(@Parameter(hidden = true) User actor, @Valid CreateOrderDTO request);

    @Operation(summary = "Confirmar y vaciar el carrito del cliente",
            description = "Usa la revisión de GET /cart como requestId. Repite exactamente los mismos datos si se interrumpe la conexión.")
    @ApiResponse(responseCode = "201", description = "Pedido creado con pago simulado")
    @ApiResponse(responseCode = "200", description = "Pedido ya creado con esa petición")
    @ApiResponse(responseCode = "409", description = "Carrito o cotización modificados")
    ResponseEntity<OrderDTO> createFromCart(@Parameter(hidden = true) User actor, @Valid CreateOrderDTO request);

    @Operation(summary = "Listar los pedidos visibles para la cuenta",
            description = "Cliente: propios. Cocina: su restaurante. Repartidor: asignados. Administración: todos.")
    PagedModel<OrderDTO.Summary> findAll(@Parameter(hidden = true) User actor, StateOrder state,
                                        @Min(0) int page, @Min(1) @Max(100) int size);

    @Operation(summary = "Listar los pedidos activos visibles para la cuenta")
    PagedModel<OrderDTO.Summary> findActive(@Parameter(hidden = true) User actor, StateOrder state,
                                           @Min(0) int page, @Min(1) @Max(100) int size);

    @Operation(summary = "Consultar el pedido no finalizado más reciente de la cuenta de cliente")
    @ApiResponse(responseCode = "200")
    @ApiResponse(responseCode = "204", description = "La cuenta no tiene pedidos en curso")
    @ApiResponse(responseCode = "403", description = "Requiere una cuenta de cliente")
    ResponseEntity<OrderDTO.Summary> findCurrent(@Parameter(hidden = true) User actor);

    @Operation(summary = "Consultar un pedido y su historial visible")
    @ApiResponse(responseCode = "200")
    @ApiResponse(responseCode = "404", description = "Pedido inexistente o fuera del ámbito de la cuenta")
    OrderDTO findById(@Parameter(hidden = true) User actor, Long id);

    @Operation(summary = "Ejecutar una acción de cocina, despacho, reparto o cancelación",
            description = "Usa la versión del detalle y un requestId por acción. El reintento idéntico no duplica el historial.")
    @ApiResponse(responseCode = "200")
    @ApiResponse(responseCode = "400", description = "Datos de la acción inválidos")
    @ApiResponse(responseCode = "403", description = "La cuenta no puede realizar la acción")
    @ApiResponse(responseCode = "404", description = "Pedido inexistente o fuera del ámbito de la cuenta")
    @ApiResponse(responseCode = "409", description = "Versión obsoleta, transición no permitida o repartidor no disponible")
    OrderDTO act(@Parameter(hidden = true) User actor, Long id, @Valid OrderCommand command);

    @Operation(summary = "Listar repartidores con cuentas habilitadas para despacho")
    List<OrderDTO.DispatchRider> dispatchRiders(@Parameter(hidden = true) User actor);

    @Operation(summary = "Consultar la configuración de reparto de un restaurante")
    DeliverySettingsDTO deliverySettings(@Parameter(hidden = true) User actor, Long id);

    @Operation(summary = "Configurar o pausar el reparto de un restaurante",
            description = "Horarios en Europe/Madrid. Si apertura y cierre coinciden, admite pedidos todo el día mientras esté habilitado.")
    @ApiResponse(responseCode = "204")
    ResponseEntity<Void> editDeliverySettings(@Parameter(hidden = true) User actor, Long id,
                                              @Valid DeliverySettingsDTO settings);
}
