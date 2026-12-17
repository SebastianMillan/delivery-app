package com.deliverysl.luxurydelivery.order.service;

import com.deliverysl.luxurydelivery.cart.model.CustomerCart;
import com.deliverysl.luxurydelivery.cart.repository.CustomerCartRepository;
import com.deliverysl.luxurydelivery.order.dto.CheckoutDTO.*;
import com.deliverysl.luxurydelivery.order.exception.OrderWorkflowException;
import com.deliverysl.luxurydelivery.order.model.CheckoutAttempt;
import com.deliverysl.luxurydelivery.order.model.CheckoutQuote;
import com.deliverysl.luxurydelivery.order.repository.CheckoutAttemptRepository;
import com.deliverysl.luxurydelivery.order.repository.CheckoutQuoteRepository;
import com.deliverysl.luxurydelivery.user.model.Client;
import com.deliverysl.luxurydelivery.user.model.User;
import com.deliverysl.luxurydelivery.user.service.AccessScopeService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import static com.deliverysl.luxurydelivery.order.model.CheckoutAttempt.Status.*;
import static com.deliverysl.luxurydelivery.user.model.AccessPermission.CHECKOUT_WRITE;

@Service
@RequiredArgsConstructor
@Transactional
public class CheckoutService {
    private static final Duration QUOTE_TTL = Duration.ofMinutes(5);
    private static final Duration PAYMENT_WINDOW = Duration.ofMinutes(10);

    private final CheckoutPricing pricing;
    private final CheckoutQuoteRepository quotes;
    private final CheckoutAttemptRepository attempts;
    private final CustomerCartRepository carts;
    private final AccessScopeService access;
    private final EntityManager entityManager;
    private final InstantSource checkoutTime;
    private final ObjectProvider<CheckoutPaymentLink> paymentLinks;

    public record StartResult(Checkout checkout, boolean created) {}

    public Quote quote(User actor, QuoteRequest request) {
        long clientId = lockClient(actor);
        CustomerCart cart = requireCart(clientId, request.cartRevision());
        Instant now = now();
        var price = pricing.price(cart, request.addressId(), now);
        var delivery = price.delivery();
        var window = new Window(delivery.estimatedFrom(), delivery.estimatedUntil());
        var quote = new CheckoutQuote(clientId, cart.getRevision(), cart.getRestaurantId(), now.plus(QUOTE_TTL),
                window, price.snapshot());
        entityManager.persist(quote);
        return new Quote(quote.getId(), quote.getCartRevision(), quote.getRestaurantId().toString(),
                quote.getExpiresAt(), price.snapshot().totals(), window);
    }

    public StartResult start(User actor, UUID key, CheckoutRequest request) {
        long clientId = lockClient(actor);
        Instant now = now();
        String fingerprint = fingerprint(request);
        var existing = attempts.findByClientIdAndIdempotencyKey(clientId, key);
        if (existing.isPresent()) {
            var attempt = existing.get();
            if (!attempt.getFingerprint().equals(fingerprint)) {
                throw conflict("checkout.key-reused", "La clave de idempotencia ya se usó con otros datos.");
            }
            attempt.expireWithoutProvider(now);
            return startResult(attempt, false);
        }

        var quote = quotes.findByIdAndClientId(request.quoteId(), clientId).orElseThrow(() ->
                new OrderWorkflowException(HttpStatus.NOT_FOUND, "quote.not-found", "No se ha encontrado la cotización."));
        if (!quote.getCartRevision().equals(request.cartRevision())) {
            throw conflict("quote.revision-mismatch", "La cotización corresponde a otra revisión del carrito.");
        }
        CustomerCart cart = requireCart(clientId, request.cartRevision());
        requireValidUntil(quote, now);
        var current = pricing.price(cart, quote.getSnapshot().address().addressId(), now);
        if (!quote.getSnapshot().equals(current.snapshot())) {
            throw conflict("quote.changed", "La carta, la dirección o la tarifa han cambiado. Revisa la cotización.");
        }
        now = now();
        requireValidUntil(quote, now);

        var blocking = attempts.findByClientIdAndCartRevisionAndStatusIn(clientId, cart.getRevision(),
                Set.of(PENDING_PAYMENT, COMPLETED, CLOSED_UNFULFILLED));
        if (blocking.isPresent()) {
            var previous = blocking.get();
            previous.expireWithoutProvider(now);
            if (previous.getStatus() != EXPIRED) {
                throw conflict("checkout.revision-in-use", "Ya existe un intento para esta revisión del carrito.");
            }
            entityManager.flush(); // Close the previous reservation before inserting its replacement.
        }

        Instant payBy = now.plus(PAYMENT_WINDOW);
        if (quote.getStartsAt().isBefore(payBy)) {
            payBy = quote.getStartsAt();
        }
        var attempt = new CheckoutAttempt(quote, key, fingerprint, payBy);
        entityManager.persist(attempt);
        return startResult(attempt, true);
    }

    public Checkout find(User actor, UUID checkoutId) {
        long clientId = lockClient(actor);
        var attempt = attempts.findByIdAndClientId(checkoutId, clientId).orElseThrow(() ->
                new OrderWorkflowException(HttpStatus.NOT_FOUND, "checkout.not-found", "No se ha encontrado el intento."));
        attempt.expireWithoutProvider(now());
        return response(attempt);
    }

    private long lockClient(User actor) {
        if (!(actor instanceof Client) || !access.permitsGlobally(actor.getId(), CHECKOUT_WRITE)) {
            throw new OrderWorkflowException(HttpStatus.FORBIDDEN, "checkout.client-required",
                    "La operación requiere una cuenta de cliente activa.");
        }
        // Share the cart writers' lock so checkout cannot reserve a revision that has already changed.
        entityManager.find(Client.class, actor.getId(), LockModeType.PESSIMISTIC_WRITE);
        return actor.getId();
    }

    private CustomerCart requireCart(long clientId, UUID revision) {
        return carts.findById(clientId).filter(cart -> cart.getRevision().equals(revision))
                .orElseThrow(() -> conflict("cart.changed", "El carrito ha cambiado. Revísalo antes de continuar."));
    }

    private void requireValidUntil(CheckoutQuote quote, Instant now) {
        if (!now.isBefore(quote.getExpiresAt()) || !now.isBefore(quote.getStartsAt())) {
            throw conflict("quote.expired", "La cotización ha caducado. Solicita otra antes de continuar.");
        }
    }

    private Instant now() {
        return checkoutTime.instant().truncatedTo(ChronoUnit.MICROS);
    }

    private StartResult startResult(CheckoutAttempt attempt, boolean created) {
        if (attempt.getStatus() == PENDING_PAYMENT && now().isBefore(attempt.getPayBy())) {
            paymentLinks.ifAvailable(link -> link.enqueue(attempt.getId()));
        }
        return new StartResult(response(attempt), created);
    }

    private Checkout response(CheckoutAttempt attempt) {
        String paymentUrl = attempt.getStatus() == PENDING_PAYMENT
                ? paymentLinks.stream().findFirst().flatMap(link -> link.findUrl(attempt.getId())).orElse(null)
                : null;
        return new Checkout(attempt.getId(), attempt.getStatus(), attempt.getStatus().getPaymentStatus(),
                attempt.getRefundStatus(), attempt.getPayBy(), Objects.toString(attempt.getOrderId(), null), paymentUrl);
    }

    private static String fingerprint(CheckoutRequest request) {
        try {
            String payload = "checkout:v1\n" + request.quoteId() + "\n" + request.cartRevision();
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(payload.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 no está disponible.", e);
        }
    }

    private static OrderWorkflowException conflict(String code, String message) {
        return new OrderWorkflowException(HttpStatus.CONFLICT, code, message);
    }
}
