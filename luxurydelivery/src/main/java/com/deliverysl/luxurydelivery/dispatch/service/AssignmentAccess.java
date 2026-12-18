package com.deliverysl.luxurydelivery.dispatch.service;

import com.deliverysl.luxurydelivery.dispatch.repository.DispatchRepository;
import com.deliverysl.luxurydelivery.dispatch.repository.DispatchRepository.Assignment;
import com.deliverysl.luxurydelivery.order.model.Order;
import com.deliverysl.luxurydelivery.order.repository.OrderRepository;
import com.deliverysl.luxurydelivery.user.model.Client;
import com.deliverysl.luxurydelivery.user.model.Rider;
import com.deliverysl.luxurydelivery.user.model.UserRole;
import com.deliverysl.luxurydelivery.user.repository.UserRepository;
import com.deliverysl.luxurydelivery.user.service.AccessScopeService;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;
import java.util.UUID;

import static com.deliverysl.luxurydelivery.user.model.AccessPermission.ORDERS_READ;
import static com.deliverysl.luxurydelivery.user.model.AccessPermission.RIDER_OPERATE;
import static com.deliverysl.luxurydelivery.user.model.UserRole.CLIENT;
import static com.deliverysl.luxurydelivery.user.model.UserRole.RIDER;

@Service
@Profile("postgres & dispatch & (assignment-chat | assignment-tracking)")
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class AssignmentAccess {
    private final UserRepository users;
    private final AccessScopeService access;
    private final OrderRepository orders;
    private final DispatchRepository dispatch;

    public Participant lockParticipant(long actorId) {
        // Same lock order as DSP-02. Never take the other participant's identity lock.
        users.lockIdentity(actorId).orElseThrow(AssignmentAccess::forbidden);
        var actor = access.requireActiveAccount(actorId);
        if (actor instanceof Client && actor.getRoles().contains(CLIENT) && access.permitsGlobally(actorId, ORDERS_READ)) {
            return new Participant(actorId, CLIENT);
        }
        if (actor instanceof Rider && actor.getRoles().contains(RIDER) && access.permitsGlobally(actorId, RIDER_OPERATE)) {
            return new Participant(actorId, RIDER);
        }
        throw forbidden();
    }

    public Optional<Context> lockById(Participant actor, UUID assignmentId) {
        return dispatch.activeAssignmentById(assignmentId)
                .filter(row -> actor.role() == CLIENT || row.riderId() == actor.id())
                // The reservation may be released while waiting for the order lock.
                .flatMap(row -> lockForOrder(actor, row.orderId()))
                .filter(context -> context.assignment().id().equals(assignmentId));
    }

    public Optional<Context> lockForOrder(Participant actor, long orderId) {
        return orders.findForUpdate(orderId)
                .filter(order -> order.isActive() && !order.getStateOrder().isClosed())
                .filter(order -> actor.role() == RIDER || (order.getClient() != null && order.getClient().getId() == actor.id()))
                .flatMap(order -> dispatch.activeAssignmentForOrder(orderId)
                        .filter(row -> order.getRider() != null && order.getRider().getId() == row.riderId()
                                && order.getRestaurant() != null && order.getRestaurant().getId() == row.restaurantId()
                                && (actor.role() == CLIENT || row.riderId() == actor.id()))
                        .map(row -> new Context(order, row)));
    }

    public static AccessDeniedException forbidden() {
        return new AccessDeniedException("Tu cuenta no tiene permiso para esta operación.");
    }

    public record Participant(long id, UserRole role) {}

    public record Context(Order order, Assignment assignment) {}
}
