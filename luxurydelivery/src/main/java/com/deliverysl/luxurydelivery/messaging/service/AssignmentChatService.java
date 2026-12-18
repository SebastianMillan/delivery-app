package com.deliverysl.luxurydelivery.messaging.service;

import com.deliverysl.luxurydelivery.dispatch.service.AssignmentAccess;
import com.deliverysl.luxurydelivery.events.OrderEvent;
import com.deliverysl.luxurydelivery.events.OrderEventOutbox;
import com.deliverysl.luxurydelivery.messaging.dto.AssignmentMessage;
import com.deliverysl.luxurydelivery.messaging.dto.AssignmentMessage.CurrentAssignment;
import com.deliverysl.luxurydelivery.messaging.dto.AssignmentMessage.Page;
import com.deliverysl.luxurydelivery.messaging.dto.AssignmentMessage.Send;
import com.deliverysl.luxurydelivery.messaging.dto.AssignmentMessage.Sender;
import com.deliverysl.luxurydelivery.messaging.repository.AssignmentMessageRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.UUID;

import static com.deliverysl.luxurydelivery.messaging.dto.AssignmentMessage.MAX_THREAD_MESSAGES;
import static com.deliverysl.luxurydelivery.user.model.UserRole.CLIENT;
import static org.springframework.http.HttpStatus.*;

@Service
@Profile("postgres & dispatch & assignment-chat")
@RequiredArgsConstructor
@Transactional
public class AssignmentChatService {
    private final AssignmentAccess access;
    private final AssignmentMessageRepository messages;
    private final OrderEventOutbox outbox;
    private final JsonMapper json;

    public CurrentAssignment current(long actorId, long orderId) {
        var actor = access.lockParticipant(actorId);
        if (actor.role() != CLIENT) {
            throw AssignmentAccess.forbidden();
        }
        var context = access.lockForOrder(actor, orderId).orElseThrow(this::notFound);
        return new CurrentAssignment(context.assignment().id());
    }

    public Page history(long actorId, UUID assignmentId, int after, int limit) {
        var actor = access.lockParticipant(actorId);
        access.lockById(actor, assignmentId).orElseThrow(this::notFound);
        var items = messages.history(assignmentId, after, limit + 1);
        boolean hasNext = items.size() > limit;
        var page = hasNext ? List.copyOf(items.subList(0, limit)) : items;
        int nextAfter = page.isEmpty() ? after : page.getLast().sequence();
        return new Page(page, nextAfter, hasNext);
    }

    public AssignmentMessage send(long actorId, UUID assignmentId, Send request) {
        var actor = access.lockParticipant(actorId);
        var order = access.lockById(actor, assignmentId).orElseThrow(this::notFound).order();
        var sender = actor.role() == CLIENT ? Sender.CLIENT : Sender.RIDER;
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

    private AssignmentChatException notFound() {
        return new AssignmentChatException(NOT_FOUND, "messaging.not-found", "No se encontró el recurso.");
    }
}
