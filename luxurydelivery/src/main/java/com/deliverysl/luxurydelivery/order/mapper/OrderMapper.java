package com.deliverysl.luxurydelivery.order.mapper;

import com.deliverysl.luxurydelivery.order.dto.OrderCart;
import com.deliverysl.luxurydelivery.order.dto.OrderDTO;
import com.deliverysl.luxurydelivery.order.dto.CheckoutDTO;
import com.deliverysl.luxurydelivery.order.dto.OperationalOrderDTO;
import com.deliverysl.luxurydelivery.order.dto.OperationalOrderDTO.DispatchStatus;
import com.deliverysl.luxurydelivery.order.dto.OperationalOrderDTO.View;
import com.deliverysl.luxurydelivery.order.exception.OrderWorkflowException;
import com.deliverysl.luxurydelivery.order.model.Order;
import com.deliverysl.luxurydelivery.order.model.OrderAction;
import com.deliverysl.luxurydelivery.order.model.OrderEvent;
import com.deliverysl.luxurydelivery.order.model.StateOrder;
import com.deliverysl.luxurydelivery.orderline.dto.OrderlineDTO;
import com.deliverysl.luxurydelivery.orderline.model.Orderline;
import com.deliverysl.luxurydelivery.user.model.UserRole;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;

@Component
public class OrderMapper {

    private static final EnumSet<OrderAction> CUSTOMER_HISTORY = EnumSet.of(
            OrderAction.CREATED, OrderAction.ACCEPT, OrderAction.REJECT, OrderAction.MARK_READY,
            OrderAction.PICK_UP, OrderAction.DELIVER, OrderAction.CANCEL, OrderAction.FAIL_DELIVERY,
            OrderAction.DELAY, OrderAction.CONFIRM_REFUND
    );

    public OrderDTO toDto(Order order, UserRole role, Long actorId, List<OrderAction> actions, Instant now) {
        boolean admin = role == UserRole.ADMIN;
        boolean rider = role == UserRole.RIDER;
        boolean riderHandling = rider && !order.getStateOrder().isClosed();
        boolean showRiderDestination = riderHandling && order.getRiderAcceptedAt() != null;
        boolean showAddress = admin || role == UserRole.CLIENT || showRiderDestination;
        var address = showAddress && order.getDeliveryStreet() != null
                ? new OrderCart.Address(order.getDeliveryStreet(), order.getDeliveryCity(), order.getDeliveryPostalCode(),
                order.getDeliveryInstructions()) : null;
        var history = order.getHistory().stream()
                .filter(event -> role != UserRole.CLIENT || CUSTOMER_HISTORY.contains(event.getAction()))
                .map(event -> event(event, admin, actorId))
                .toList();

        return new OrderDTO(
                order.getId(), order.getStateOrder(), order.getCreateDate(),
                order.getOrderlineList().stream().map(line -> line(line, rider)).toList(),
                rider ? null : order.getTotal(),
                admin && order.getEmployee() != null ? order.getEmployee().getName() : null,
                (admin || showRiderDestination) && order.getClient() != null ? order.getClient().getName() : null,
                admin && order.getRider() != null ? order.getRider().getName() : null, order.isActive(),
                order.getVersion(), restaurantId(order), restaurantName(order),
                admin || riderHandling ? order.getPickupAddress() : null,
                (admin || rider) && order.getRider() != null ? order.getRider().getId() : null,
                order.getRider() != null, order.getRiderAcceptedAt(), address,
                rider ? null : order.getPreparationNote(),
                rider ? null : order.getSubtotal(), rider ? null : order.getDeliveryFee(), rider ? null : order.getCurrency(),
                rider ? null : order.getPaymentStatus(),
                order.getEstimatedFrom(), order.getEstimatedUntil(), order.getAcceptBy(),
                acceptanceOverdue(order, now), order.getOpenIncident() != null,
                admin ? order.getOpenIncident() : null, actions, history
        );
    }

    public OrderDTO.Summary toSummary(Order order, UserRole role, Instant now) {
        return new OrderDTO.Summary(order.getId(), order.getStateOrder(), order.getVersion(), order.getCreateDate(),
                restaurantId(order), restaurantName(order), order.getRider() != null, order.getRiderAcceptedAt(),
                role == UserRole.RIDER ? null : order.getTotal(), role == UserRole.RIDER ? null : order.getCurrency(),
                role == UserRole.RIDER ? null : order.getPaymentStatus(), order.getEstimatedUntil(), order.getAcceptBy(),
                acceptanceOverdue(order, now), order.getOpenIncident() != null);
    }

    private OrderlineDTO line(Orderline line, boolean rider) {
        return new OrderlineDTO(line.getId(), productName(line), line.getQuantity(),
                rider ? null : line.getSubtotal(), line.isActive(), line.getProduct().getId(),
                rider ? null : line.getUnitPrice(),
                rider ? List.of() : List.copyOf(line.getAllergenNames()));
    }

    public OperationalOrderDTO.Kitchen toKitchen(Order order, List<String> actions) {
        // Use the legacy checkout window when a historical order has no saved deadline.
        Instant acceptBy = order.getAcceptBy() == null ? order.getCreateDate().plus(10, ChronoUnit.MINUTES)
                : order.getAcceptBy();
        return new OperationalOrderDTO.Kitchen(order.getId().toString(), restaurantId(order).toString(),
                order.getStateOrder(), order.getVersion(), order.getCreateDate(), View.KITCHEN, actions, lines(order), acceptBy);
    }

    public OperationalOrderDTO.Dispatch toDispatch(Order order) {
        DispatchStatus status = order.getStateOrder().isClosed() ? DispatchStatus.CLOSED
                : order.getRider() == null ? DispatchStatus.UNASSIGNED : DispatchStatus.ASSIGNED;
        return new OperationalOrderDTO.Dispatch(order.getId().toString(), restaurantId(order).toString(),
                order.getStateOrder(), order.getVersion(), order.getCreateDate(), View.DISPATCH, List.of(), status);
    }

    public OperationalOrderDTO.Client toClient(Order order) {
        if (order.getCurrency() == null || order.getEstimatedFrom() == null || order.getEstimatedUntil() == null) {
            throw unavailableReceipt();
        }
        var totals = new CheckoutDTO.Totals(order.getCurrency(), minorUnits(order.getSubtotal()),
                minorUnits(order.getDeliveryFee()), 0, minorUnits(order.getTotal()));
        var window = new CheckoutDTO.Window(order.getEstimatedFrom(), order.getEstimatedUntil());
        String refundStatus = switch (order.getPaymentStatus()) {
            case REFUND_PENDING -> "REFUND_PENDING";
            case REFUNDED -> "REFUNDED";
            case null, default -> "NONE";
        };
        return new OperationalOrderDTO.Client(order.getId().toString(), restaurantId(order).toString(),
                order.getStateOrder(), order.getVersion(), order.getCreateDate(), View.CLIENT, List.of(), lines(order),
                totals, window, refundStatus);
    }

    private List<OperationalOrderDTO.Line> lines(Order order) {
        return order.getOrderlineList().stream().filter(Orderline::isActive)
                .map(line -> new OperationalOrderDTO.Line(
                        line.getProduct().getId().toString(), productName(line), line.getQuantity()))
                .toList();
    }

    private long minorUnits(BigDecimal amount) {
        if (amount != null) {
            try {
                long minor = amount.movePointRight(2).longValueExact();
                if (minor >= 0 && minor <= 9_007_199_254_740_991L) {
                    return minor;
                }
            } catch (ArithmeticException ignored) {
                // A historical total that cannot be represented exactly is not a valid v1 receipt.
            }
        }
        throw unavailableReceipt();
    }

    private OrderWorkflowException unavailableReceipt() {
        return new OrderWorkflowException(HttpStatus.UNPROCESSABLE_ENTITY, "order.receipt-unavailable",
                "El pedido no dispone de un recibo compatible con esta vista.");
    }

    private String productName(Orderline line) {
        return line.getProductName() != null ? line.getProductName() : line.getProduct().getName();
    }

    private OrderDTO.Event event(OrderEvent event, boolean admin, Long actorId) {
        boolean own = Objects.equals(actorId, event.getActorId());
        return new OrderDTO.Event(event.getAction(), event.getStateAfter(), admin ? event.getPaymentAfter() : null,
                event.getOccurredAt(), event.getActorRole(), admin || own ? event.getActorId() : null,
                admin ? event.getRiderId() : null, admin || own ? event.getReason() : null, event.getDelayMinutes());
    }

    private Long restaurantId(Order order) {
        return order.getRestaurant() == null ? null : order.getRestaurant().getId();
    }

    private String restaurantName(Order order) {
        return order.getRestaurant() == null ? null : order.getRestaurant().getName();
    }

    private boolean acceptanceOverdue(Order order, Instant now) {
        return order.getStateOrder() == StateOrder.PENDING && order.getAcceptBy() != null
                && !now.isBefore(order.getAcceptBy());
    }
}
