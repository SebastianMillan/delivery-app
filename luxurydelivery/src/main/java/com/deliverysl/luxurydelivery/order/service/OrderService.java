package com.deliverysl.luxurydelivery.order.service;

import com.deliverysl.luxurydelivery.dispatch.repository.DispatchRepository;
import com.deliverysl.luxurydelivery.dispatch.service.DispatchException;
import com.deliverysl.luxurydelivery.dispatch.service.OrderAssignmentPort;
import com.deliverysl.luxurydelivery.events.OrderEventOutbox;
import com.deliverysl.luxurydelivery.order.dto.OperationalOrderCommand;
import com.deliverysl.luxurydelivery.order.dto.OperationalOrderDTO;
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
import com.deliverysl.luxurydelivery.order.repository.CheckoutAttemptRepository;
import com.deliverysl.luxurydelivery.order.repository.OrderRepository;
import com.deliverysl.luxurydelivery.user.model.AccessPermission;
import com.deliverysl.luxurydelivery.user.model.Client;
import com.deliverysl.luxurydelivery.user.model.Employee;
import com.deliverysl.luxurydelivery.user.model.Rider;
import com.deliverysl.luxurydelivery.user.model.User;
import com.deliverysl.luxurydelivery.user.model.UserRole;
import com.deliverysl.luxurydelivery.user.repository.RiderRepository;
import com.deliverysl.luxurydelivery.user.repository.UserRepository;
import com.deliverysl.luxurydelivery.user.service.AccessScopeService;
import com.deliverysl.luxurydelivery.utils.DefaultsIds;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.time.Instant;
import java.time.InstantSource;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class OrderService implements OrderAssignmentPort {
    private static final int EXPIRATION_BATCH_SIZE = 25;
    private static final List<OrderAction> KITCHEN_ACTIONS =
            List.of(OrderAction.ACCEPT, OrderAction.REJECT, OrderAction.MARK_READY);

    private static final List<StateOrder> CLOSED_STATES = Arrays.stream(StateOrder.values())
            .filter(StateOrder::isClosed).toList();

    private final OrderRepository orders;
    private final RiderRepository riders;
    private final OrderMapper mapper;
    private final AccessScopeService access;
    private final UserRepository users;
    private final CheckoutAttemptRepository attempts;
    private final ObjectProvider<OrderEventOutbox> outbox;
    private final ObjectProvider<DispatchRepository> dispatch;
    private final Environment environment;
    private final JsonMapper json;
    private final InstantSource checkoutTime;

    @Value("${app.orders.simulated-payment:false}")
    private boolean simulatedPayment;

    @Transactional(readOnly = true)
    public OrderDTO get(User actor, Long orderId) {
        Scope scope = scopeOf(actor);
        Order order = orders.findById(orderId).orElseThrow(() -> new OrderNotFoundException(orderId));
        requireVisible(order, scope);
        return detail(order, scope, checkoutTime.instant());
    }

    @Transactional(readOnly = true)
    public Page<OrderDTO.Summary> list(User actor, StateOrder state, boolean activeOnly, int page, int size) {
        Scope scope = scopeOf(actor);
        Instant now = checkoutTime.instant();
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
                .map(order -> mapper.toSummary(order, scope.role(), checkoutTime.instant()));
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

    @Transactional(noRollbackFor = AcceptanceExpired.class)
    public OrderDTO act(User actor, Long orderId, OrderCommand command) {
        Scope scope = scopeOf(actor);
        if (command.action() == OrderAction.ASSIGN && scope.role() == UserRole.ADMIN
                && command.riderId() != null && dispatch.getIfAvailable() != null && !dispatchEnabled()) {
            users.lockIdentity(command.riderId());
        }
        Order order = orders.findForUpdate(orderId).orElseThrow(() -> new OrderNotFoundException(orderId));
        requireVisible(order, scope);
        if (isDeliveryAction(command.action()) && requiresDeliveryProof(order)) {
            throw conflict("order.delivery-via-assignment", "Confirma esta operación desde la asignación de reparto.");
        }
        Instant now = checkoutTime.instant();
        execute(order, scope, command, now, false);
        return detail(order, scope, now);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void accept(AcceptOffer command) {
        // DSP holds the rider identity, then the order and active site, before reserving the offer.
        Order order = orders.findForUpdate(command.orderId())
                .orElseThrow(() -> assignmentConflict("order-unavailable", "El pedido no admite asignación."));
        if (order.getVersion() != command.expectedOrderVersion()) {
            throw assignmentConflict("stale-version", "El pedido ha cambiado.");
        }
        if (!order.isActive() || order.getRestaurant() == null
                || order.getRestaurant().getId() != command.restaurantId()
                || command.restaurantId() == DefaultsIds.DEFAULT_RESTAURANT_ID || !order.getRestaurant().isActive()
                || order.getRider() != null || order.getOpenIncident() != null
                || !isAssignableState(order.getStateOrder())) {
            throw assignmentConflict("order-unavailable", "El pedido no admite asignación.");
        }
        Rider rider = riders.findById(command.riderId()).filter(this::canDeliver)
                .orElseThrow(() -> new DispatchException(HttpStatus.UNPROCESSABLE_CONTENT,
                        "dispatch.rider-unavailable", "El rider no está disponible para esta sede."));
        if (previousCommand(order, rider.getId(), command.requestId()).isPresent()) {
            throw assignmentConflict("request-id-reused", "Ese identificador corresponde a otro comando.");
        }

        Instant now = checkoutTime.instant();
        assignRider(order, rider, now);
        order.addEvent(OrderEvent.builder().action(OrderAction.ASSIGN)
                .stateAfter(order.getStateOrder()).paymentAfter(order.getPaymentStatus())
                .occurredAt(now).actorRole(UserRole.RIDER).actorId(rider.getId()).riderId(rider.getId())
                .requestId(command.requestId()).expectedVersion(command.expectedOrderVersion()).build());
        orders.flush();
        publish(order, "dispatch.assignment-accepted", command.requestId(), now,
                json.createObjectNode().put("assignmentId", command.assignmentId().toString()));
    }

    // The assignment service supplies the locked, authorized order and never passes the PIN to ORD.
    @Transactional(propagation = Propagation.MANDATORY)
    public void advanceAssignment(Rider rider, Order order, OrderAction action, UUID requestId, Instant now) {
        if (!isDeliveryAction(action) || order.getRider() == null || !rider.getId().equals(order.getRider().getId())) {
            throw forbidden();
        }
        var command = new OrderCommand(requestId, order.getVersion(), action, null, null, null);
        execute(order, new Scope(rider, UserRole.RIDER, null), command, now, true);
    }

    public boolean canAdvanceAssignment(Order order, OrderAction action, Instant now) {
        return isDeliveryAction(action) && stateAllows(order, action, UserRole.RIDER, now);
    }

    @Transactional(noRollbackFor = AcceptanceExpired.class)
    public OperationalOrderDTO actV1(User actor, Long orderId, OperationalOrderCommand request) {
        OrderCommand command = operationalCommand(request);
        boolean customerAction = command.action() == OrderAction.CANCEL;
        // Membership writers use the same identity lock before changing the actor's permissions.
        users.lockIdentity(actor.getId()).orElseThrow(this::forbidden);
        var grants = access.resolve(actor.getId());
        var permission = customerAction ? AccessPermission.ORDERS_CANCEL : AccessPermission.ORDERS_KITCHEN;
        boolean authorized = customerAction ? grants.permissions().contains(permission)
                : grants.memberships().stream().anyMatch(membership -> membership.permissions().contains(permission));
        if (!authorized) {
            throw forbidden();
        }

        Order order = orders.findForUpdate(orderId).orElseThrow(this::operationalNotFound);
        Long restaurantId = order.getRestaurant() == null ? null : order.getRestaurant().getId();
        boolean inScope = customerAction ? order.getClient() != null && actor.getId().equals(order.getClient().getId())
                : grants.permitsAt(restaurantId, permission);
        if (!order.isActive() || restaurantId == null || restaurantId == DefaultsIds.DEFAULT_RESTAURANT_ID || !inScope) {
            throw operationalNotFound();
        }
        var scope = new Scope(actor, customerAction ? UserRole.CLIENT : UserRole.EMPLOYEE, restaurantId);
        Instant now = checkoutTime.instant();
        execute(order, scope, command, now, true);
        return customerAction ? mapper.toClient(order) : mapper.toKitchen(order, kitchenActions(order, now));
    }

    private OrderCommand operationalCommand(OperationalOrderCommand request) {
        var action = OrderAction.valueOf(request.action());
        if (!isOperationalAction(action)) {
            throw new OrderWorkflowException(HttpStatus.UNPROCESSABLE_ENTITY, "order.unsupported-action",
                    "Esta acción aún no está habilitada en v1.");
        }
        var version = request.expectedVersion();
        if (!version.isIntegralNumber() || !version.canConvertToLong()
                || version.longValue() < 0 || version.longValue() > 9_007_199_254_740_991L) {
            throw badCommand("La versión debe ser un entero no negativo.");
        }
        boolean hasReason = action == OrderAction.REJECT || action == OrderAction.CANCEL;
        if ((!hasReason && request.reason() != null) || request.delayMinutes() != null) {
            throw badCommand("La petición incluye campos que no corresponden a esta acción.");
        }
        if (hasReason && (request.reason() == null || request.reason().isBlank() || request.reason().strip().length() > 300)) {
            throw new OrderWorkflowException(HttpStatus.UNPROCESSABLE_ENTITY, "order.invalid-reason",
                    "Indica un motivo de hasta 300 caracteres.");
        }
        return new OrderCommand(request.requestId(), version.longValue(), action, null, request.reason(), null);
    }

    private OrderWorkflowException operationalNotFound() {
        return new OrderWorkflowException(HttpStatus.NOT_FOUND, "order.not-found", "No se ha encontrado el pedido.");
    }

    private void execute(Order order, Scope scope, OrderCommand command, Instant now, boolean v1) {
        OrderAction action = command.action();
        if (!roleAllows(action, scope.role())) {
            throw forbidden();
        }
        String reason = command.reason() == null || command.reason().isBlank() ? null : command.reason().strip();
        validateCommand(command, reason);
        OrderEvent previous = previousCommand(order, scope.id(), command.requestId()).orElse(null);
        if (previous != null) {
            if (!matches(previous, command, reason)) {
                throw conflict("order.request-id-reused", "Ya se usó ese identificador para otra acción.");
            }
            return;
        }

        if (order.getVersion() != command.expectedVersion()) {
            throw conflict("order.stale-version", "El pedido ha cambiado. Actualiza el detalle antes de continuar.");
        }
        if (action == OrderAction.ACCEPT && expireIfDue(order, now)) {
            // Return a conflict after committing the system transition and its outbox event.
            throw new AcceptanceExpired();
        }
        if (!stateAllows(order, action, scope.role(), now) || (v1 && !operableV1(order))) {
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
        if ((isOperationalAction(action) && order.isVerifiedPayment()) || (v1 && isDeliveryAction(action))) {
            publishStateChange(order, command.requestId(), now);
        }
    }

    private Optional<OrderEvent> previousCommand(Order order, Long actorId, UUID requestId) {
        return order.getHistory().stream()
                .filter(event -> requestId.equals(event.getRequestId()) && actorId.equals(event.getActorId()))
                .findFirst();
    }

    @Transactional
    public int expireDueOrders() {
        Instant now = checkoutTime.instant();
        int expired = 0;
        for (Order order : orders.findDueForUpdate(now, EXPIRATION_BATCH_SIZE)) {
            if (expireIfDue(order, now)) {
                expired++;
            }
        }
        return expired;
    }

    private boolean expireIfDue(Order order, Instant now) {
        if (!acceptanceExpired(order, now)) {
            return false;
        }
        close(order, StateOrder.CANCELLED);
        order.addEvent(OrderEvent.builder().action(OrderAction.CANCEL)
                .stateAfter(order.getStateOrder()).paymentAfter(order.getPaymentStatus())
                .occurredAt(now).reason("Venció el plazo de aceptación de cocina.").build());
        orders.flush();
        publishStateChange(order, order.getCheckoutId(), now);
        return true;
    }

    private boolean acceptanceExpired(Order order, Instant now) {
        return order.getStateOrder() == StateOrder.PENDING && order.isVerifiedPayment()
                && order.getPaymentStatus() == PaymentStatus.CAPTURED && order.getAcceptBy() != null
                && !now.isBefore(order.getAcceptBy());
    }

    private void publishStateChange(Order order, UUID correlationId, Instant now) {
        publish(order, "order.state-changed", correlationId, now,
                json.createObjectNode().put("state", order.getStateOrder().name()));
    }

    private void publish(Order order, String type, UUID correlationId, Instant now, ObjectNode payload) {
        var events = outbox.getObject();
        String aggregateId = order.getId().toString();
        long sequence = events.nextSequence(aggregateId);
        if (sequence == 1 && order.isVerifiedPayment()) {
            throw new IllegalStateException("The verified order's creation event is missing");
        }
        events.append(new com.deliverysl.luxurydelivery.events.OrderEvent(UUID.randomUUID(), type,
                1, aggregateId, order.getVersion(), sequence, now, correlationId, payload));
    }

    private void apply(Order order, Scope scope, OrderCommand command, String reason, Instant now) {
        switch (command.action()) {
            case ACCEPT -> {
                if (scope.user() instanceof Employee employee) {
                    order.setEmployee(employee);
                }
                if (order.getPaymentStatus() == PaymentStatus.AUTHORIZED) {
                    order.setPaymentStatus(PaymentStatus.CAPTURED);
                }
                order.setStateOrder(StateOrder.IN_KITCHEN);
            }
            case REJECT, CANCEL -> close(order, StateOrder.CANCELLED);
            case MARK_READY -> order.setStateOrder(StateOrder.READY);
            case ASSIGN -> {
                var reservations = dispatch.getIfAvailable();
                if (dispatchEnabled() || (reservations != null
                        && reservations.hasActiveReservation(order.getId(), command.riderId()))) {
                    throw conflict("order.assignment-via-dispatch", "Asigna el pedido mediante una oferta de reparto.");
                }
                Rider rider = riders.findById(command.riderId())
                        .filter(this::canDeliver)
                        .orElseThrow(() -> conflict("order.rider-unavailable", "Ese repartidor no está disponible."));
                if (order.getRider() != null && rider.getId().equals(order.getRider().getId())) {
                    throw conflict("order.rider-already-assigned", "El pedido ya tiene asignado ese repartidor.");
                }
                assignRider(order, rider, null);
                if (reservations != null) {
                    reservations.invalidateForOrder(order.getId());
                }
            }
            case UNASSIGN -> {
                assignRider(order, null, null);
                releaseAssignment(order);
            }
            case ACKNOWLEDGE_ASSIGNMENT -> order.setRiderAcceptedAt(now);
            case PICK_UP -> order.setStateOrder(StateOrder.ON_DELIVERY);
            case DELIVER -> {
                order.setStateOrder(StateOrder.DELIVERED);
                releaseAssignment(order);
            }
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
        releaseAssignment(order);
        if (order.getPaymentStatus() == PaymentStatus.AUTHORIZED) {
            order.setPaymentStatus(PaymentStatus.RELEASED);
        } else if (order.getPaymentStatus() == PaymentStatus.CAPTURED) {
            order.setPaymentStatus(PaymentStatus.REFUND_PENDING);
            if (order.isVerifiedPayment()) {
                attempts.markRefundPending(order.getId());
            }
        }
    }

    private void assignRider(Order order, Rider rider, Instant acceptedAt) {
        order.setRider(rider);
        order.setRiderAcceptedAt(acceptedAt);
    }

    private void releaseAssignment(Order order) {
        // Release needs only the already-locked order; never acquire a rider lock after it.
        var reservations = dispatch.getIfAvailable();
        if (reservations != null) {
            reservations.releaseForOrder(order.getId());
        }
    }

    private boolean dispatchEnabled() {
        return environment.matchesProfiles("postgres & dispatch");
    }

    private boolean requiresDeliveryProof(Order order) {
        var dispatchStore = dispatch.getIfAvailable();
        return dispatchStore != null && dispatchStore.protectsLegacyDelivery(order.getId(),
                environment.matchesProfiles("postgres & dispatch & delivery-proof"));
    }

    private boolean isDeliveryAction(OrderAction action) {
        return action == OrderAction.PICK_UP || action == OrderAction.DELIVER;
    }

    private boolean isAssignableState(StateOrder state) {
        return state == StateOrder.IN_KITCHEN || state == StateOrder.READY;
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

    private boolean isOperationalAction(OrderAction action) {
        return action == OrderAction.CANCEL || KITCHEN_ACTIONS.contains(action);
    }

    List<String> kitchenActions(Order order) {
        return kitchenActions(order, checkoutTime.instant());
    }

    private List<String> kitchenActions(Order order, Instant now) {
        if (!operableV1(order)) {
            return List.of();
        }
        return KITCHEN_ACTIONS.stream()
                .filter(action -> stateAllows(order, action, UserRole.EMPLOYEE, now))
                .map(OrderAction::name)
                .toList();
    }

    private boolean operableV1(Order order) {
        return order.getStateOrder() != StateOrder.PENDING || hasConsumablePayment(order);
    }

    private boolean hasConsumablePayment(Order order) {
        return order.isVerifiedPayment() ? order.getPaymentStatus() == PaymentStatus.CAPTURED
                : simulatedPayment && order.getPaymentStatus() == PaymentStatus.AUTHORIZED;
    }

    private boolean stateAllows(Order order, OrderAction action, UserRole role, Instant now) {
        StateOrder state = order.getStateOrder();
        boolean assigned = order.getRider() != null;
        boolean acknowledged = order.getRiderAcceptedAt() != null;
        boolean incident = order.getOpenIncident() != null;
        boolean beforePickup = !state.isClosed() && state != StateOrder.ON_DELIVERY;
        return switch (action) {
            case ACCEPT -> state == StateOrder.PENDING && !incident && !acceptanceExpired(order, now)
                    && hasConsumablePayment(order);
            case REJECT -> state == StateOrder.PENDING;
            case MARK_READY -> state == StateOrder.IN_KITCHEN && !incident;
            case ASSIGN -> isAssignableState(state);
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
        boolean usesProof = scope.role() == UserRole.RIDER && requiresDeliveryProof(order);
        List<OrderAction> actions = Arrays.stream(OrderAction.values())
                .filter(action -> roleAllows(action, scope.role()) && stateAllows(order, action, scope.role(), now))
                .filter(action -> action != OrderAction.ASSIGN || !dispatchEnabled())
                .filter(action -> !usesProof || !isDeliveryAction(action))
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

    private DispatchException assignmentConflict(String code, String message) {
        return new DispatchException(HttpStatus.CONFLICT, "dispatch." + code, message);
    }

    private static final class AcceptanceExpired extends OrderWorkflowException {
        private AcceptanceExpired() {
            super(HttpStatus.CONFLICT, "order.acceptance-expired", "Venció el plazo de aceptación del pedido.");
        }
    }

    private record Scope(User user, UserRole role, Long restaurantId) {
        Long id() {
            return user.getId();
        }
    }
}
