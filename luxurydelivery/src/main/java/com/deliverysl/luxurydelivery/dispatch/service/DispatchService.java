package com.deliverysl.luxurydelivery.dispatch.service;

import com.deliverysl.luxurydelivery.dispatch.dto.DispatchOfferDTO;
import com.deliverysl.luxurydelivery.dispatch.dto.DispatchOfferDTO.Availability;
import com.deliverysl.luxurydelivery.dispatch.dto.DispatchOfferDTO.Issue;
import com.deliverysl.luxurydelivery.dispatch.dto.DispatchOfferDTO.Page;
import com.deliverysl.luxurydelivery.dispatch.dto.DispatchOfferDTO.Response;
import com.deliverysl.luxurydelivery.dispatch.dto.EligibleRider;
import com.deliverysl.luxurydelivery.dispatch.repository.DispatchRepository;
import com.deliverysl.luxurydelivery.dispatch.repository.DispatchRepository.Shift;
import com.deliverysl.luxurydelivery.dispatch.repository.DispatchRepository.StoredOffer;
import com.deliverysl.luxurydelivery.user.dto.AccessScope.Membership;
import com.deliverysl.luxurydelivery.user.repository.UserRepository;
import com.deliverysl.luxurydelivery.user.service.AccessScopeService;
import com.deliverysl.luxurydelivery.utils.DefaultsIds;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

import static com.deliverysl.luxurydelivery.dispatch.dto.DispatchOfferDTO.Action.ACCEPT;
import static com.deliverysl.luxurydelivery.dispatch.dto.DispatchOfferDTO.Status.*;
import static com.deliverysl.luxurydelivery.user.model.AccessPermission.DISPATCH_WRITE;
import static com.deliverysl.luxurydelivery.user.model.AccessPermission.RIDER_OPERATE;
import static org.springframework.http.HttpStatus.BAD_REQUEST;
import static org.springframework.http.HttpStatus.CONFLICT;
import static org.springframework.http.HttpStatus.NOT_FOUND;
import static org.springframework.http.HttpStatus.UNPROCESSABLE_CONTENT;

@Service
@Profile("postgres & dispatch")
@RequiredArgsConstructor
@Transactional
public class DispatchService {
    private final DispatchRepository dispatch;
    private final AccessScopeService access;
    private final UserRepository users;
    private final OrderAssignmentPort assignment;

    public Availability updateAvailability(long riderId, Long restaurantId, Availability request) {
        users.lockIdentity(riderId);
        requireRider(riderId);
        Shift previous = dispatch.findShift(riderId).orElse(null);
        if (restaurantId == null && previous != null) {
            restaurantId = previous.restaurantId();
        }
        if (restaurantId == null) {
            if (!request.available()) {
                return request;
            }
            var sites = dispatch.activeRestaurants();
            if (sites.size() != 1) {
                throw problem(UNPROCESSABLE_CONTENT, "site-required", "Indica la sede para activar la disponibilidad.");
            }
            restaurantId = sites.getFirst();
        }
        if ((request.available() || previous == null || previous.restaurantId() != restaurantId)
                && !dispatch.activeRestaurant(restaurantId)) {
            throw notFound();
        }
        if (previous != null && previous.available() && (!request.available() || previous.restaurantId() != restaurantId)) {
            dispatch.invalidateForRider(riderId);
        }
        dispatch.saveShift(riderId, restaurantId, request.available());
        return request;
    }

    public IssuedOffer issue(long dispatcherId, long orderId, Issue request) {
        long riderId = riderId(request.riderId());
        // AUTH-01 also locks identities in ascending order before changing their permissions.
        users.lockIdentity(Math.min(dispatcherId, riderId));
        if (dispatcherId != riderId) {
            users.lockIdentity(Math.max(dispatcherId, riderId));
        }
        var order = dispatch.findOrder(orderId, dispatchSites(dispatcherId), true).orElseThrow(this::notFound);
        var previous = dispatch.findIssued(orderId, dispatcherId, request.requestId());
        if (previous.isPresent()) {
            var recorded = previous.get();
            if (!recorded.offer().riderId().equals(request.riderId()) || recorded.issueOrderVersion() != request.expectedVersion()) {
                throw reusedRequest();
            }
            return new IssuedOffer(recorded.offer(), false);
        }
        if (order.version() != request.expectedVersion()) {
            throw problem(CONFLICT, "stale-version", "El pedido ha cambiado.");
        }
        if (!order.offerable()) {
            throw problem(CONFLICT, "order-unavailable", "El pedido no admite ofertas.");
        }
        if (!access.permitsGlobally(riderId, RIDER_OPERATE) || !dispatch.eligible(riderId, order.restaurantId())) {
            throw riderUnavailable();
        }
        var created = dispatch.issue(orderId, riderId, order.restaurantId(), dispatcherId, request.requestId(), order.version())
                .orElseThrow(() -> problem(CONFLICT, "offer-pending", "Ya existe una oferta vigente para este rider."));
        return new IssuedOffer(created.offer(), true);
    }

    @Transactional(readOnly = true)
    public Page listForOrder(long dispatcherId, long orderId, int page, int size) {
        dispatch.findOrder(orderId, dispatchSites(dispatcherId), false).orElseThrow(this::notFound);
        return page(dispatch.listForOrder(orderId, page, size), page, size);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public EligibleRider.Page listEligibleRiders(long dispatcherId, long restaurantId, int page, int size) {
        if (restaurantId == DefaultsIds.DEFAULT_RESTAURANT_ID
                || !access.resolve(dispatcherId).permitsAt(restaurantId, DISPATCH_WRITE)) {
            throw notFound();
        }
        var riders = dispatch.listEligibleRiders(restaurantId, page, size);
        return new EligibleRider.Page(riders.stream().limit(size).toList(), page, size, riders.size() > size);
    }

    @Transactional(readOnly = true)
    public Page listMine(long riderId, int page, int size) {
        requireRider(riderId);
        return page(dispatch.listForRider(riderId, page, size), page, size);
    }

    public DispatchOfferDTO respond(long riderId, UUID offerId, Response request) {
        users.lockIdentity(riderId);
        requireRider(riderId);
        var recorded = ownedOffer(riderId, offerId);
        boolean accept = request.action() == ACCEPT;
        var resultStatus = accept ? ACCEPTED : DECLINED;
        if (request.requestId().equals(recorded.responseRequestId())) {
            if (recorded.offer().status() != resultStatus || !request.expectedVersion().equals(recorded.responseOfferVersion())) {
                throw reusedRequest();
            }
            return recorded.offer();
        }
        requireOpen(recorded, request.expectedVersion());
        if (!accept) {
            return dispatch.resolve(offerId, DECLINED, request.requestId(), request.expectedVersion(), null)
                    .orElseThrow(this::offerClosed).offer();
        }

        long orderId = Long.parseLong(recorded.offer().orderId());
        long restaurantId = Long.parseLong(recorded.offer().restaurantId());
        var order = dispatch.findOrder(orderId, List.of(restaurantId), true)
                .filter(DispatchRepository.OrderSnapshot::offerable).orElseThrow(this::offerClosed);
        requireOpen(ownedOffer(riderId, offerId), request.expectedVersion());
        if (!dispatch.eligible(riderId, restaurantId)) {
            throw riderUnavailable();
        }
        UUID assignmentId = UUID.randomUUID();
        var accepted = dispatch.resolve(offerId, ACCEPTED, request.requestId(), request.expectedVersion(), assignmentId)
                .orElseThrow(this::offerClosed);
        assignment.accept(new OrderAssignmentPort.AcceptOffer(orderId, restaurantId, riderId, offerId, assignmentId,
                request.requestId(), request.expectedVersion(), order.version()));
        dispatch.invalidateForOrder(orderId);
        return accepted.offer();
    }

    private StoredOffer ownedOffer(long riderId, UUID offerId) {
        return dispatch.findForRider(offerId, riderId).orElseThrow(this::notFound);
    }

    private void requireOpen(StoredOffer offer, long expectedVersion) {
        if (offer.offer().status() != PENDING) {
            throw offerClosed();
        }
        if (offer.offer().version() != expectedVersion) {
            throw problem(CONFLICT, "stale-version", "La oferta ha cambiado.");
        }
    }

    private List<Long> dispatchSites(long actorId) {
        var sites = access.resolve(actorId).memberships().stream()
                .filter(m -> m.restaurantId() != DefaultsIds.DEFAULT_RESTAURANT_ID && m.permissions().contains(DISPATCH_WRITE))
                .map(Membership::restaurantId).toList();
        if (sites.isEmpty()) {
            throw new AccessDeniedException("Se requiere permiso de despacho en una sede.");
        }
        return sites;
    }

    private void requireRider(long riderId) {
        if (!access.permitsGlobally(riderId, RIDER_OPERATE)) {
            throw new AccessDeniedException("Se requiere permiso efectivo de rider.");
        }
    }

    private Page page(List<DispatchOfferDTO> offers, int page, int size) {
        return new Page(offers.stream().limit(size).toList(), page, size, offers.size() > size);
    }

    private long riderId(String id) {
        try {
            return Long.parseLong(id);
        } catch (NumberFormatException e) {
            throw problem(BAD_REQUEST, "invalid-rider-id", "El identificador del rider no es válido.");
        }
    }

    private DispatchException notFound() {
        return problem(NOT_FOUND, "not-found", "No se encontró el recurso.");
    }

    private DispatchException offerClosed() {
        return problem(CONFLICT, "offer-closed", "La oferta ya no está vigente.");
    }

    private DispatchException riderUnavailable() {
        return problem(UNPROCESSABLE_CONTENT, "rider-unavailable", "El rider no está disponible para esta sede.");
    }

    private DispatchException reusedRequest() {
        return problem(CONFLICT, "request-id-reused", "Ese identificador corresponde a otro comando.");
    }

    private DispatchException problem(HttpStatus status, String code, String message) {
        return new DispatchException(status, "dispatch." + code, message);
    }

    public record IssuedOffer(DispatchOfferDTO offer, boolean created) {}
}
