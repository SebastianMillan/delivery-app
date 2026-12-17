package com.deliverysl.luxurydelivery.order.service;

import com.deliverysl.luxurydelivery.order.dto.OrderCommand;
import com.deliverysl.luxurydelivery.order.dto.OrderDTO;
import com.deliverysl.luxurydelivery.order.exception.OrderNotFoundException;
import com.deliverysl.luxurydelivery.order.exception.OrderWorkflowException;
import com.deliverysl.luxurydelivery.order.mapper.OrderMapper;
import com.deliverysl.luxurydelivery.order.model.Order;
import com.deliverysl.luxurydelivery.order.model.OrderAction;
import com.deliverysl.luxurydelivery.order.model.OrderEvent;
import com.deliverysl.luxurydelivery.order.model.PaymentStatus;
import com.deliverysl.luxurydelivery.order.model.StateOrder;
import com.deliverysl.luxurydelivery.order.repository.OrderRepository;
import com.deliverysl.luxurydelivery.user.model.AccessPermission;
import com.deliverysl.luxurydelivery.user.model.Client;
import com.deliverysl.luxurydelivery.user.model.Employee;
import com.deliverysl.luxurydelivery.user.model.Rider;
import com.deliverysl.luxurydelivery.user.model.User;
import com.deliverysl.luxurydelivery.user.model.UserRole;
import com.deliverysl.luxurydelivery.user.repository.RiderRepository;
import com.deliverysl.luxurydelivery.user.service.AccessScopeService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

@Service
@RequiredArgsConstructor
public class OrderService {

    private static final List<StateOrder> CLOSED_STATES = Arrays.stream(StateOrder.values())
            .filter(StateOrder::isClosed).toList();

    private final OrderRepository orders;
    private final RiderRepository riders;
    private final OrderMapper mapper;
    private final AccessScopeService access;

    @Value("${app.orders.simulated-payment:false}")
    private boolean simulatedPayment;

    @Transactional(readOnly = true)
    public OrderDTO get(User actor, Long orderId) {
        Scope scope = scopeOf(actor);
        Order order = orders.findById(orderId).orElseThrow(() -> new OrderNotFoundException(orderId));
        requireVisible(order, scope);
        return detail(order, scope, Instant.now());
    }

    @Transactional(readOnly = true)
    public Page<OrderDTO.Summary> list(User actor, StateOrder state, boolean activeOnly, int page, int size) {
        Scope scope = scopeOf(actor);
        Instant now = Instant.now();
        return orders.findVisible(scope.role() == UserRole.ADMIN,
                        scope.role() == UserRole.CLIENT ? scope.id() : null, scope.restaurantId(),
                        scope.role() == UserRole.RIDER ? scope.id() : null, state, activeOnly,
                        PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "createDate", "id")))
                .map(order -> mapper.toSummary(order, scope.role(), now));
    }

    @Transactional(readOnly = true)
    public Optional<OrderDTO.Summary> currentForCustomer(User actor) {
        Scope scope = scopeOf(actor);
        if (scope.role() != UserRole.CLIENT) {
            throw forbidden();
        }
        return orders.findFirstByClientIdAndActiveTrueAndStateOrderNotInOrderByCreateDateDescIdDesc(
                        scope.id(), CLOSED_STATES)
                .map(order -> mapper.toSummary(order, scope.role(), Instant.now()));
    }

    @Transactional(readOnly = true)
    public List<OrderDTO.DispatchRider> dispatchRiders(User actor) {
        if (scopeOf(actor).role() != UserRole.ADMIN) {
            throw forbidden();
        }
        return riders.findAllByActiveTrue().stream().filter(this::canDeliver)
                .map(rider -> new OrderDTO.DispatchRider(rider.getId(), rider.getName() + " " + rider.getSurnames()))
                .sorted(Comparator.comparing(OrderDTO.DispatchRider::name))
                .toList();
    }

    @Transactional
    public OrderDTO act(User actor, Long orderId, OrderCommand command) {
        Scope scope = scopeOf(actor);
        Order order = orders.findForUpdate(orderId).orElseThrow(() -> new OrderNotFoundException(orderId));
        requireVisible(order, scope);

        OrderAction action = command.action();
        if (!roleAllows(action, scope.role())) {
            throw forbidden();
        }
        String reason = command.reason() == null || command.reason().isBlank() ? null : command.reason().strip();
        validateCommand(command, reason);
        Instant now = Instant.now();
        OrderEvent previous = order.getHistory().stream()
                .filter(event -> command.requestId().equals(event.getRequestId()) && scope.id().equals(event.getActorId()))
                .findFirst().orElse(null);
        if (previous != null) {
            if (!matches(previous, command, reason)) {
                throw conflict("order.request-id-reused", "Ya se usó ese identificador para otra acción.");
            }
            return detail(order, scope, now);
        }

        if (order.getVersion() != command.expectedVersion()) {
            throw conflict("order.stale-version", "El pedido ha cambiado. Actualiza el detalle antes de continuar.");
        }
        if (!stateAllows(order, action, scope.role())) {
            throw conflict("order.invalid-transition", "Esta acción no está disponible en la situación actual del pedido.");
        }

        Long riderBefore = order.getRider() == null ? null : order.getRider().getId();
        apply(order, scope, command, reason, now);
        order.addEvent(OrderEvent.builder()
                .action(action).stateAfter(order.getStateOrder()).paymentAfter(order.getPaymentStatus())
                .occurredAt(now).actorRole(scope.role()).actorId(scope.id())
                .riderId(action == OrderAction.ASSIGN ? command.riderId() : riderBefore)
                .requestId(command.requestId()).expectedVersion(command.expectedVersion())
                .reason(reason).delayMinutes(command.delayMinutes()).build());
        orders.flush();
        return detail(order, scope, now);
    }

    private void apply(Order order, Scope scope, OrderCommand command, String reason, Instant now) {
        switch (command.action()) {
            case ACCEPT -> {
                order.setEmployee((Employee) scope.user());
                if (order.getPaymentStatus() == PaymentStatus.AUTHORIZED) {
                    order.setPaymentStatus(PaymentStatus.CAPTURED);
                }
                order.setStateOrder(StateOrder.IN_KITCHEN);
            }
            case REJECT, CANCEL -> close(order, StateOrder.CANCELLED);
            case MARK_READY -> order.setStateOrder(StateOrder.READY);
            case ASSIGN -> {
                Rider rider = riders.findById(command.riderId())
                        .filter(this::canDeliver)
                        .orElseThrow(() -> conflict("order.rider-unavailable", "Ese repartidor no está disponible."));
                if (order.getRider() != null && rider.getId().equals(order.getRider().getId())) {
                    throw conflict("order.rider-already-assigned", "El pedido ya tiene asignado ese repartidor.");
                }
                order.setRider(rider);
                order.setRiderAcceptedAt(null);
            }
            case UNASSIGN -> {
                order.setRider(null);
                order.setRiderAcceptedAt(null);
            }
            case ACKNOWLEDGE_ASSIGNMENT -> order.setRiderAcceptedAt(now);
            case PICK_UP -> order.setStateOrder(StateOrder.ON_DELIVERY);
            case DELIVER -> order.setStateOrder(StateOrder.DELIVERED);
            case REPORT_INCIDENT -> order.setOpenIncident(reason);
            case RESOLVE_INCIDENT -> order.setOpenIncident(null);
            case FAIL_DELIVERY -> close(order, StateOrder.NOT_DELIVERED);
            case DELAY -> {
                Instant from = order.getEstimatedFrom().plus(command.delayMinutes(), ChronoUnit.MINUTES);
                Instant until = order.getEstimatedUntil().plus(command.delayMinutes(), ChronoUnit.MINUTES);
                if (!until.isAfter(now)) {
                    throw conflict("order.estimate-expired", "La nueva estimación debe quedar en el futuro.");
                }
                order.setEstimatedFrom(from);
                order.setEstimatedUntil(until);
            }
            case CONFIRM_REFUND -> order.setPaymentStatus(PaymentStatus.REFUNDED);
            case CREATED -> throw forbidden();
        }
    }

    private void close(Order order, StateOrder finalState) {
        order.setStateOrder(finalState);
        order.setOpenIncident(null);
        if (order.getPaymentStatus() == PaymentStatus.AUTHORIZED) {
            order.setPaymentStatus(PaymentStatus.RELEASED);
        } else if (order.getPaymentStatus() == PaymentStatus.CAPTURED) {
            order.setPaymentStatus(PaymentStatus.REFUND_PENDING);
        }
    }

    private boolean roleAllows(OrderAction action, UserRole role) {
        return switch (action) {
            case ACCEPT, REJECT, MARK_READY -> role == UserRole.EMPLOYEE;
            case ASSIGN, UNASSIGN, RESOLVE_INCIDENT, FAIL_DELIVERY, CONFIRM_REFUND -> role == UserRole.ADMIN;
            case ACKNOWLEDGE_ASSIGNMENT, PICK_UP, DELIVER -> role == UserRole.RIDER;
            case CANCEL -> role == UserRole.CLIENT || role == UserRole.ADMIN;
            case DELAY -> role == UserRole.EMPLOYEE || role == UserRole.ADMIN;
            case REPORT_INCIDENT -> role != UserRole.CLIENT;
            case CREATED -> false;
        };
    }

    private boolean stateAllows(Order order, OrderAction action, UserRole role) {
        StateOrder state = order.getStateOrder();
        boolean assigned = order.getRider() != null;
        boolean acknowledged = order.getRiderAcceptedAt() != null;
        boolean incident = order.getOpenIncident() != null;
        boolean beforePickup = !state.isClosed() && state != StateOrder.ON_DELIVERY;
        return switch (action) {
            case ACCEPT -> state == StateOrder.PENDING && !incident
                    && ((simulatedPayment && !order.isVerifiedPayment() && order.getPaymentStatus() == PaymentStatus.AUTHORIZED)
                    || (order.isVerifiedPayment() && order.getPaymentStatus() == PaymentStatus.CAPTURED));
            case REJECT -> state == StateOrder.PENDING;
            case MARK_READY -> state == StateOrder.IN_KITCHEN && !incident;
            case ASSIGN -> state == StateOrder.IN_KITCHEN || state == StateOrder.READY;
            case UNASSIGN -> beforePickup && assigned;
            case ACKNOWLEDGE_ASSIGNMENT -> beforePickup && assigned && !acknowledged;
            case PICK_UP -> state == StateOrder.READY && acknowledged && !incident;
            case DELIVER -> state == StateOrder.ON_DELIVERY && !incident;
            case CANCEL -> role == UserRole.CLIENT ? state == StateOrder.PENDING : beforePickup;
            case REPORT_INCIDENT -> !state.isClosed() && !incident
                    && (role != UserRole.EMPLOYEE || beforePickup);
            case RESOLVE_INCIDENT -> !state.isClosed() && incident;
            case FAIL_DELIVERY -> state == StateOrder.ON_DELIVERY && incident;
            case DELAY -> !state.isClosed() && order.getEstimatedUntil() != null
                    && (role == UserRole.ADMIN || beforePickup);
            case CONFIRM_REFUND -> !order.isVerifiedPayment() && state.isClosed()
                    && order.getPaymentStatus() == PaymentStatus.REFUND_PENDING;
            case CREATED -> false;
        };
    }

    private void validateCommand(OrderCommand command, String reason) {
        boolean needsReason = switch (command.action()) {
            case REJECT, CANCEL, REPORT_INCIDENT, RESOLVE_INCIDENT, FAIL_DELIVERY, DELAY, UNASSIGN -> true;
            default -> false;
        };
        if (needsReason && reason == null) {
            throw badCommand("Indica el motivo de la acción.");
        }
        if ((command.action() == OrderAction.ASSIGN) != (command.riderId() != null)) {
            throw badCommand("Indica el repartidor únicamente al asignar.");
        }
        if ((command.action() == OrderAction.DELAY) != (command.delayMinutes() != null)) {
            throw badCommand("Indica los minutos únicamente al registrar un retraso.");
        }
    }

    private boolean matches(OrderEvent event, OrderCommand command, String reason) {
        return event.getAction() == command.action()
                && Objects.equals(event.getExpectedVersion(), command.expectedVersion())
                && Objects.equals(event.getReason(), reason)
                && Objects.equals(event.getDelayMinutes(), command.delayMinutes())
                && (command.action() != OrderAction.ASSIGN || Objects.equals(event.getRiderId(), command.riderId()));
    }

    private OrderDTO detail(Order order, Scope scope, Instant now) {
        List<OrderAction> actions = Arrays.stream(OrderAction.values())
                .filter(action -> roleAllows(action, scope.role()) && stateAllows(order, action, scope.role()))
                .toList();
        return mapper.toDto(order, scope.role(), scope.id(), actions, now);
    }

    private boolean canDeliver(Rider rider) {
        return rider.isEnabled() && rider.isAccountNonLocked() && rider.isAccountNonExpired()
                && rider.isCredentialsNonExpired() && rider.getRoles() != null && rider.getRoles().contains(UserRole.RIDER)
                && access.permitsGlobally(rider.getId(), AccessPermission.RIDER_OPERATE);
    }

    private Scope scopeOf(User user) {
        if (user != null && user.getRoles() != null) {
            var roles = user.getRoles();
            if (roles.contains(UserRole.ADMIN)) {
                return new Scope(user, UserRole.ADMIN, null);
            }
            if (roles.contains(UserRole.CLIENT) && user instanceof Client) {
                return new Scope(user, UserRole.CLIENT, null);
            }
            if (roles.contains(UserRole.EMPLOYEE) && user instanceof Employee employee
                    && employee.getRestaurant() != null
                    && access.resolve(user.getId()).permitsAt(employee.getRestaurant().getId(), AccessPermission.ORDERS_KITCHEN)) {
                return new Scope(user, UserRole.EMPLOYEE, employee.getRestaurant().getId());
            }
            if (user instanceof Rider rider && canDeliver(rider)) {
                return new Scope(user, UserRole.RIDER, null);
            }
        }
        throw forbidden();
    }

    private void requireVisible(Order order, Scope scope) {
        boolean visible = switch (scope.role()) {
            case ADMIN -> true;
            case CLIENT -> order.getClient() != null && scope.id().equals(order.getClient().getId());
            case EMPLOYEE -> order.getRestaurant() != null && scope.restaurantId().equals(order.getRestaurant().getId());
            case RIDER -> order.getRider() != null && scope.id().equals(order.getRider().getId());
        };
        if (!visible) {
            throw new OrderNotFoundException(order.getId());
        }
    }

    private OrderWorkflowException badCommand(String message) {
        return new OrderWorkflowException(HttpStatus.BAD_REQUEST, "order.invalid-action", message);
    }

    private OrderWorkflowException forbidden() {
        return new OrderWorkflowException(HttpStatus.FORBIDDEN, "order.action-forbidden",
                "Tu cuenta no puede realizar esta acción.");
    }

    private OrderWorkflowException conflict(String code, String message) {
        return new OrderWorkflowException(HttpStatus.CONFLICT, code, message);
    }

    private record Scope(User user, UserRole role, Long restaurantId) {
        Long id() {
            return user.getId();
        }
    }
}
