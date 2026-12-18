package com.deliverysl.luxurydelivery.tracking.service;

import com.deliverysl.luxurydelivery.dispatch.service.AssignmentAccess;
import com.deliverysl.luxurydelivery.dispatch.service.AssignmentAccess.Context;
import com.deliverysl.luxurydelivery.tracking.dto.AssignmentLocation;
import com.deliverysl.luxurydelivery.tracking.dto.AssignmentLocation.Sample;
import com.deliverysl.luxurydelivery.tracking.repository.AssignmentLocationRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static com.deliverysl.luxurydelivery.order.model.StateOrder.ON_DELIVERY;
import static com.deliverysl.luxurydelivery.tracking.dto.AssignmentLocation.Status.*;
import static com.deliverysl.luxurydelivery.user.model.UserRole.CLIENT;
import static com.deliverysl.luxurydelivery.user.model.UserRole.RIDER;
import static org.springframework.http.HttpStatus.*;

@Service
@Profile("postgres & dispatch & assignment-tracking")
@RequiredArgsConstructor
@Transactional
public class AssignmentLocationService {
    static final Duration RETENTION = Duration.ofMinutes(10);
    public static final int SEND_INTERVAL_SECONDS = 5;

    private final AssignmentAccess access;
    private final AssignmentLocationRepository locations;
    private final InstantSource checkoutTime;

    public AssignmentLocation forOrder(long actorId, long orderId) {
        var actor = access.lockParticipant(actorId);
        if (actor.role() != CLIENT) {
            throw AssignmentAccess.forbidden();
        }
        var context = access.lockForOrder(actor, orderId).filter(AssignmentLocationService::inDelivery)
                .orElseThrow(AssignmentLocationService::notFound);
        return latest(context.assignment().id());
    }

    public AssignmentLocation forAssignment(long actorId, UUID assignmentId) {
        var actor = access.lockParticipant(actorId);
        access.lockById(actor, assignmentId).filter(AssignmentLocationService::inDelivery)
                .orElseThrow(AssignmentLocationService::notFound);
        return latest(assignmentId);
    }

    public void publish(long actorId, UUID assignmentId, Sample sample) {
        var actor = access.lockParticipant(actorId);
        if (actor.role() != RIDER) {
            throw AssignmentAccess.forbidden();
        }
        var context = access.lockById(actor, assignmentId).filter(AssignmentLocationService::inDelivery)
                .orElseThrow(AssignmentLocationService::notFound);
        Instant now = checkoutTime.instant().truncatedTo(ChronoUnit.MILLIS);
        Instant sampledAt = sample.sampledAt();
        var previous = locations.find(assignmentId).orElse(null);
        if (previous != null) {
            if (sample.equals(previous.position()) && sampledAt.isAfter(now.minus(RETENTION))) {
                return;
            }
            if (sample.sequence() <= previous.sequence() || !sampledAt.isAfter(previous.sampledAt())) {
                throw new Rejection(CONFLICT, "tracking.superseded-sample", "La muestra ya no puede sustituir la última posición.");
            }
        }
        var pickedUpAt = locations.pickedUpAt(context.order().getId()).orElseThrow(AssignmentLocationService::notFound);
        if (sampledAt.isBefore(pickedUpAt.truncatedTo(ChronoUnit.MILLIS)) || sampledAt.isBefore(now.minusSeconds(60))
                || sampledAt.isAfter(now.plusSeconds(5))) {
            throw new Rejection(UNPROCESSABLE_CONTENT, "tracking.sample-time", "La hora de la muestra está fuera del intervalo admitido.");
        }
        if (previous != null && now.isBefore(previous.receivedAt().plusSeconds(SEND_INTERVAL_SECONDS))) {
            throw new Rejection(TOO_MANY_REQUESTS, "tracking.rate-limit", "Espera antes de enviar otra posición.");
        }
        locations.save(assignmentId, sample, now);
    }

    private AssignmentLocation latest(UUID assignmentId) {
        var previous = locations.find(assignmentId).orElse(null);
        Instant now = checkoutTime.instant();
        if (previous == null || previous.position() == null || !previous.sampledAt().isAfter(now.minus(RETENTION))) {
            return new AssignmentLocation(assignmentId, UNAVAILABLE, null, null);
        }
        long ageSeconds = Math.max(0, Duration.between(previous.sampledAt(), now).toSeconds());
        var status = now.isBefore(previous.sampledAt().plusSeconds(30)) ? CURRENT : LAST_KNOWN;
        return new AssignmentLocation(assignmentId, status, previous.position(), ageSeconds);
    }

    private static boolean inDelivery(Context context) {
        return context.order().getStateOrder() == ON_DELIVERY;
    }

    private static Rejection notFound() {
        return new Rejection(NOT_FOUND, "tracking.not-found", "No se encontró el recurso.");
    }

    public static final class Rejection extends RuntimeException {
        private final HttpStatus status;
        private final String code;

        public Rejection(HttpStatus status, String code, String message) {
            super(message);
            this.status = status;
            this.code = code;
        }

        public HttpStatus status() { return status; }
        public String code() { return code; }
    }
}
