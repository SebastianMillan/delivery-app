package com.deliverysl.luxurydelivery.dispatch.service;

import com.deliverysl.luxurydelivery.dispatch.dto.DeliveryAssignmentDTO;
import com.deliverysl.luxurydelivery.dispatch.dto.DeliveryAssignmentDTO.Action;
import com.deliverysl.luxurydelivery.dispatch.dto.DeliveryAssignmentDTO.AddressView;
import com.deliverysl.luxurydelivery.dispatch.dto.DeliveryAssignmentDTO.Command;
import com.deliverysl.luxurydelivery.dispatch.dto.DeliveryAssignmentDTO.DeliveryPin;
import com.deliverysl.luxurydelivery.dispatch.repository.DeliveryProofRepository;
import com.deliverysl.luxurydelivery.dispatch.repository.DeliveryProofRepository.Proof;
import com.deliverysl.luxurydelivery.dispatch.repository.DispatchRepository;
import com.deliverysl.luxurydelivery.dispatch.repository.DispatchRepository.Assignment;
import com.deliverysl.luxurydelivery.order.model.Order;
import com.deliverysl.luxurydelivery.order.model.OrderAction;
import com.deliverysl.luxurydelivery.order.repository.OrderRepository;
import com.deliverysl.luxurydelivery.order.service.OrderService;
import com.deliverysl.luxurydelivery.user.model.Client;
import com.deliverysl.luxurydelivery.user.model.Rider;
import com.deliverysl.luxurydelivery.user.model.User;
import com.deliverysl.luxurydelivery.user.model.UserRole;
import com.deliverysl.luxurydelivery.user.repository.UserRepository;
import com.deliverysl.luxurydelivery.user.service.AccessScopeService;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

import static com.deliverysl.luxurydelivery.dispatch.dto.DeliveryAssignmentDTO.Action.*;
import static com.deliverysl.luxurydelivery.order.model.StateOrder.DELIVERED;
import static com.deliverysl.luxurydelivery.order.model.StateOrder.ON_DELIVERY;
import static com.deliverysl.luxurydelivery.user.model.AccessPermission.DELIVERY_PIN_READ;
import static com.deliverysl.luxurydelivery.user.model.AccessPermission.RIDER_OPERATE;
import static org.springframework.http.HttpStatus.*;

@Service
@Profile("postgres & dispatch & delivery-proof")
@RequiredArgsConstructor
@Transactional
public class DeliveryAssignmentService {
    private static final Duration PIN_TTL = Duration.ofMinutes(30);
    private static final Pattern PIN = Pattern.compile("[0-9]{6}");

    private final DispatchRepository dispatch;
    private final DeliveryProofRepository proofs;
    private final OrderRepository orders;
    private final OrderService writer;
    private final UserRepository users;
    private final AccessScopeService access;
    private final DeliveryPinCode codes;
    private final InstantSource checkoutTime;

    public Optional<DeliveryAssignmentDTO> current(long actorId) {
        Rider rider = lockRider(actorId);
        return dispatch.activeAssignmentForRider(rider.getId()).flatMap(this::lockAssignment)
                .filter(context -> context.assignment().active()).map(context -> view(context, checkoutTime.instant()));
    }

    public DeliveryAssignmentDTO detail(long actorId, UUID id) {
        Rider rider = lockRider(actorId);
        return view(requireAssignment(id, rider), checkoutTime.instant());
    }

    public DeliveryPin pin(long actorId, long orderId) {
        // The owner takes only their own identity and the order, never the rider identity after the order.
        if (!(lockIdentity(actorId) instanceof Client) || !access.permitsGlobally(actorId, DELIVERY_PIN_READ)) {
            throw forbidden();
        }
        Order order = orders.findForUpdate(orderId).orElseThrow(this::notFound);
        if (!order.isActive() || order.getClient() == null || order.getClient().getId() != actorId) {
            throw notFound();
        }
        var assignment = dispatch.activeAssignmentForOrder(orderId).filter(current -> matches(order, current))
                .orElseThrow(this::pinUnavailable);
        var proof = proofs.find(assignment.id()).orElseThrow(this::pinUnavailable);
        if (order.getStateOrder() != ON_DELIVERY || !pinUsable(proof, checkoutTime.instant())) {
            throw pinUnavailable();
        }
        return new DeliveryPin(codes.forAssignment(assignment.id()), proof.expiresAt());
    }

    @Transactional(noRollbackFor = RejectedPin.class)
    public DeliveryAssignmentDTO act(long actorId, UUID id, Command command) {
        OrderAction action = validate(command);
        Rider rider = lockRider(actorId);
        var context = requireAssignment(id, rider);
        var proof = context.proof();
        Instant now = checkoutTime.instant();
        long version = command.expectedVersion().longValue();
        UUID request = command.requestId();

        if (proof != null && request.equals(proof.pickupRequestId())) {
            if (action != OrderAction.PICK_UP || version != 0) {
                throw reusedRequest();
            }
            return view(context, now);
        }
        if (proof != null && request.equals(proof.deliveryRequestId())) {
            if (action != OrderAction.DELIVER || version != 1 || !codes.matches(id, command.pin().stringValue())) {
                throw reusedRequest();
            }
            return view(context, now);
        }
        if (version != context.version()) {
            throw problem(CONFLICT, "dispatch.stale-version", "La asignación ha cambiado.");
        }
        if (!context.assignment().active() || !writer.canAdvanceAssignment(context.order(), action, now)) {
            throw problem(CONFLICT, "dispatch.invalid-transition", "La asignación no admite esta acción.");
        }

        if (action == OrderAction.PICK_UP) {
            writer.advanceAssignment(rider, context.order(), action, request, now);
            proofs.start(id, request, now.plus(PIN_TTL));
        } else {
            verifyPin(id, proof, request, command.pin().stringValue(), now);
            writer.advanceAssignment(rider, context.order(), action, request, now);
            proofs.consume(id, request, now);
        }
        return view(requireAssignment(id, rider), now);
    }

    private void verifyPin(UUID id, Proof proof, UUID request, String submitted, Instant now) {
        if (proof == null) {
            throw pinUnavailable();
        }
        if (proof.failedRequests().contains(request)) {
            throw new RejectedPin();
        }
        if (!now.isBefore(proof.expiresAt())) {
            throw problem(UNPROCESSABLE_CONTENT, "delivery.pin-expired", "El PIN ha caducado.");
        }
        if (proof.exhausted()) {
            throw problem(TOO_MANY_REQUESTS, "delivery.pin-attempts-exhausted", "Se agotaron los intentos de entrega.");
        }
        if (!codes.matches(id, submitted)) {
            proofs.fail(id, request);
            throw new RejectedPin();
        }
    }

    private OrderAction validate(Command command) {
        Action action = command.action();
        if (action != PICK_UP && action != DELIVER) {
            throw problem(UNPROCESSABLE_CONTENT, "dispatch.unsupported-action", "Esta acción aún no está habilitada.");
        }
        var version = command.expectedVersion();
        if (!version.isIntegralNumber() || !version.canConvertToLong()
                || version.longValue() < 0 || version.longValue() > 9_007_199_254_740_991L
                || command.caseId() != null || command.reason() != null) {
            throw invalidRequest();
        }
        if (action == PICK_UP && command.pin() == null) {
            return OrderAction.PICK_UP;
        }
        if (action == DELIVER && command.pin() != null && command.pin().isString()
                && PIN.matcher(command.pin().stringValue()).matches()) {
            return OrderAction.DELIVER;
        }
        throw invalidRequest();
    }

    private Context requireAssignment(UUID id, Rider rider) {
        return dispatch.assignmentForRider(id, rider.getId()).flatMap(this::lockAssignment)
                .orElseThrow(this::notFound);
    }

    private Optional<Context> lockAssignment(Assignment snapshot) {
        // Refresh the reservation after waiting for the order; UNASSIGN need not lock the rider.
        return orders.findForUpdate(snapshot.orderId()).filter(order -> matches(order, snapshot))
                .flatMap(order -> dispatch.assignmentForRider(snapshot.id(), snapshot.riderId())
                        .flatMap(assignment -> visibleContext(order, assignment)));
    }

    private Optional<Context> visibleContext(Order order, Assignment assignment) {
        var proof = proofs.find(assignment.id()).orElse(null);
        if ((assignment.active() && !order.getStateOrder().isClosed())
                || (order.getStateOrder() == DELIVERED && proof != null && proof.deliveryRequestId() != null)) {
            return Optional.of(new Context(order, assignment, proof));
        }
        return Optional.empty();
    }

    private boolean matches(Order order, Assignment assignment) {
        return order.isActive() && order.getRider() != null && order.getRider().getId() == assignment.riderId()
                && order.getRestaurant() != null && order.getRestaurant().getId() == assignment.restaurantId();
    }

    private DeliveryAssignmentDTO view(Context context, Instant now) {
        var order = context.order();
        var assignment = context.assignment();
        List<Action> actions = List.of();
        AddressView pickup = null;
        AddressView delivery = null;
        if (assignment.active()) {
            if (writer.canAdvanceAssignment(order, OrderAction.PICK_UP, now)) {
                actions = List.of(PICK_UP);
            } else if (writer.canAdvanceAssignment(order, OrderAction.DELIVER, now) && pinUsable(context.proof(), now)) {
                actions = List.of(DELIVER);
            }
            if (order.getStateOrder() == ON_DELIVERY) {
                delivery = address(order.getDeliveryStreet(), order.getDeliveryCity(), order.getDeliveryPostalCode());
            } else {
                var restaurant = order.getRestaurant();
                var settings = restaurant.getDelivery();
                // Never combine a historical street with the postal code of a new pickup site.
                if (settings != null && settings.getPickupAddress() != null
                        && settings.getPickupAddress().equals(order.getPickupAddress())) {
                    pickup = address(order.getPickupAddress(), restaurant.getLocation(), settings.getPostalCode());
                }
            }
        }
        return new DeliveryAssignmentDTO(assignment.id(), Long.toString(assignment.orderId()),
                Long.toString(assignment.riderId()), Long.toString(assignment.restaurantId()),
                assignment.active() ? DeliveryAssignmentDTO.Status.ACTIVE : DeliveryAssignmentDTO.Status.COMPLETED,
                order.getStateOrder(), context.version(), actions, pickup, delivery);
    }

    private AddressView address(String line, String locality, String postalCode) {
        return StringUtils.hasText(line) && StringUtils.hasText(locality) && StringUtils.hasText(postalCode)
                ? new AddressView(line, locality, postalCode) : null;
    }

    private boolean pinUsable(Proof proof, Instant now) {
        return proof != null && proof.deliveryRequestId() == null && !proof.exhausted() && now.isBefore(proof.expiresAt());
    }

    private Rider lockRider(long id) {
        if (lockIdentity(id) instanceof Rider rider && rider.getRoles() != null && rider.getRoles().contains(UserRole.RIDER)
                && access.permitsGlobally(id, RIDER_OPERATE)) {
            return rider;
        }
        throw forbidden();
    }

    private User lockIdentity(long id) {
        users.lockIdentity(id).orElseThrow(this::forbidden);
        return users.findById(id).orElseThrow(this::forbidden);
    }

    private DispatchException forbidden() {
        return problem(FORBIDDEN, "access.forbidden", "Tu cuenta no tiene permiso para esta operación.");
    }

    private DispatchException notFound() {
        return problem(NOT_FOUND, "dispatch.not-found", "No se encontró el recurso.");
    }

    private DispatchException pinUnavailable() {
        return problem(CONFLICT, "delivery.pin-unavailable", "No hay un PIN de entrega vigente.");
    }

    private DispatchException reusedRequest() {
        return problem(CONFLICT, "dispatch.request-id-reused", "Ese identificador corresponde a otro comando.");
    }

    private DispatchException invalidRequest() {
        return problem(BAD_REQUEST, "request.invalid-body", "El cuerpo de la petición no es válido.");
    }

    private DispatchException problem(HttpStatus status, String code, String message) {
        return new DispatchException(status, code, message);
    }

    private record Context(Order order, Assignment assignment, Proof proof) {
        int version() {
            return proof == null ? 0 : proof.version();
        }
    }

    private static final class RejectedPin extends DispatchException {
        private RejectedPin() {
            super(UNPROCESSABLE_CONTENT, "delivery.pin-invalid", "El PIN no es válido.");
        }
    }
}
