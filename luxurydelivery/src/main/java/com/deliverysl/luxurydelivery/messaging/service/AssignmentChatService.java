package com.deliverysl.luxurydelivery.messaging.service;

import com.deliverysl.luxurydelivery.dispatch.repository.DispatchRepository;
import com.deliverysl.luxurydelivery.dispatch.repository.DispatchRepository.Assignment;
import com.deliverysl.luxurydelivery.events.OrderEvent;
import com.deliverysl.luxurydelivery.events.OrderEventOutbox;
import com.deliverysl.luxurydelivery.messaging.dto.AssignmentMessage;
import com.deliverysl.luxurydelivery.messaging.dto.AssignmentMessage.CurrentAssignment;
import com.deliverysl.luxurydelivery.messaging.dto.AssignmentMessage.Page;
import com.deliverysl.luxurydelivery.messaging.dto.AssignmentMessage.Send;
import com.deliverysl.luxurydelivery.messaging.dto.AssignmentMessage.Sender;
import com.deliverysl.luxurydelivery.messaging.repository.AssignmentMessageRepository;
import com.deliverysl.luxurydelivery.order.model.Order;
import com.deliverysl.luxurydelivery.order.repository.OrderRepository;
import com.deliverysl.luxurydelivery.user.model.Client;
import com.deliverysl.luxurydelivery.user.model.Rider;
import com.deliverysl.luxurydelivery.user.model.UserRole;
import com.deliverysl.luxurydelivery.user.repository.UserRepository;
import com.deliverysl.luxurydelivery.user.service.AccessScopeService;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.UUID;

import static com.deliverysl.luxurydelivery.messaging.dto.AssignmentMessage.MAX_THREAD_MESSAGES;
import static com.deliverysl.luxurydelivery.user.model.AccessPermission.ORDERS_READ;
import static com.deliverysl.luxurydelivery.user.model.AccessPermission.RIDER_OPERATE;
import static org.springframework.http.HttpStatus.*;

@Service
@Profile("postgres & dispatch & assignment-chat")
@RequiredArgsConstructor
@Transactional
public class AssignmentChatService {
    private final UserRepository users;
    private final AccessScopeService access;
    private final OrderRepository orders;
    private final DispatchRepository dispatch;
    private final AssignmentMessageRepository messages;
    private final OrderEventOutbox outbox;
    private final JsonMapper json;

    public CurrentAssignment current(long actorId, long orderId) {
        if (lockActor(actorId) != Sender.CLIENT) {
            throw forbidden();
        }
        var order = lockOpenOrder(orderId);
        var assignment = currentReservation(order, actorId, Sender.CLIENT);
        return new CurrentAssignment(assignment.id());
    }

    public Page history(long actorId, UUID assignmentId, int after, int limit) {
        var sender = lockActor(actorId);
        lockThread(assignmentId, actorId, sender);
        var items = messages.history(assignmentId, after, limit + 1);
        boolean hasNext = items.size() > limit;
        var page = hasNext ? List.copyOf(items.subList(0, limit)) : items;
        int nextAfter = page.isEmpty() ? after : page.getLast().sequence();
        return new Page(page, nextAfter, hasNext);
    }

    public AssignmentMessage send(long actorId, UUID assignmentId, Send request) {
        var sender = lockActor(actorId);
        var order = lockThread(assignmentId, actorId, sender);
        var previous = messages.findByRequest(assignmentId, actorId, request.clientMessageId()).orElse(null);
        if (previous != null) {
            if (!previous.text().equals(request.text())) {
                throw new AssignmentChatException(CONFLICT, "messaging.client-message-id-reused",
                        "Ese identificador corresponde a otro mensaje.");
            }
            return previous;
        }
        int sequence = messages.nextSequence(assignmentId);
        if (sequence > MAX_THREAD_MESSAGES) {
            throw new AssignmentChatException(CONFLICT, "messaging.thread-full", "El hilo alcanzó su límite de mensajes.");
        }
        AssignmentMessage message;
        try {
            message = messages.insert(assignmentId, actorId, sender, request, sequence);
        } catch (DataAccessException failure) {
            // PostgreSQL exception details can contain the inserted row.
            throw new AssignmentChatException(INTERNAL_SERVER_ERROR, "messaging.failed", "No se pudo guardar el mensaje.");
        }
        String aggregateId = order.getId().toString();
        outbox.append(new OrderEvent(UUID.randomUUID(), "message.created", 1, aggregateId, order.getVersion(),
                outbox.nextSequence(aggregateId), message.createdAt(), message.messageId(),
                json.createObjectNode().put("messageId", message.messageId().toString())));
        return message;
    }

    private Sender lockActor(long actorId) {
        // Same lock order as DSP-02. Never take the other participant's identity lock.
        users.lockIdentity(actorId).orElseThrow(this::forbidden);
        var actor = access.requireActiveAccount(actorId);
        if (actor instanceof Client && actor.getRoles().contains(UserRole.CLIENT)
                && access.permitsGlobally(actorId, ORDERS_READ)) {
            return Sender.CLIENT;
        }
        if (actor instanceof Rider && actor.getRoles().contains(UserRole.RIDER)
                && access.permitsGlobally(actorId, RIDER_OPERATE)) {
            return Sender.RIDER;
        }
        throw forbidden();
    }

    private Order lockThread(UUID assignmentId, long actorId, Sender sender) {
        var snapshot = dispatch.activeAssignmentById(assignmentId)
                .filter(row -> sender == Sender.CLIENT || row.riderId() == actorId).orElseThrow(this::notFound);
        var order = lockOpenOrder(snapshot.orderId());
        // The reservation may be released while waiting for the order lock.
        if (!currentReservation(order, actorId, sender).id().equals(assignmentId)) {
            throw notFound();
        }
        return order;
    }

    private Order lockOpenOrder(long orderId) {
        return orders.findForUpdate(orderId)
                .filter(order -> order.isActive() && !order.getStateOrder().isClosed()).orElseThrow(this::notFound);
    }

    private Assignment currentReservation(Order order, long actorId, Sender sender) {
        if (sender == Sender.CLIENT && (order.getClient() == null || order.getClient().getId() != actorId)) {
            throw notFound();
        }
        return dispatch.activeAssignmentForOrder(order.getId())
                .filter(row -> order.getRider() != null && order.getRider().getId() == row.riderId()
                        && order.getRestaurant() != null && order.getRestaurant().getId() == row.restaurantId()
                        && (sender == Sender.CLIENT || row.riderId() == actorId))
                .orElseThrow(this::notFound);
    }

    private AssignmentChatException forbidden() {
        return new AssignmentChatException(FORBIDDEN, "access.forbidden", "Tu cuenta no tiene permiso para esta operación.");
    }

    private AssignmentChatException notFound() {
        return new AssignmentChatException(NOT_FOUND, "messaging.not-found", "No se encontró el recurso.");
    }
}
