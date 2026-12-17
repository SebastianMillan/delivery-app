package com.deliverysl.luxurydelivery.order.service;

import com.deliverysl.luxurydelivery.cart.service.CustomerCartService;
import com.deliverysl.luxurydelivery.events.OrderEventOutbox;
import com.deliverysl.luxurydelivery.order.exception.OrderWorkflowException;
import com.deliverysl.luxurydelivery.order.model.CheckoutAttempt;
import com.deliverysl.luxurydelivery.order.model.CheckoutQuote;
import com.deliverysl.luxurydelivery.order.model.Order;
import com.deliverysl.luxurydelivery.order.model.OrderAction;
import com.deliverysl.luxurydelivery.order.model.OrderEvent;
import com.deliverysl.luxurydelivery.order.model.PaymentStatus;
import com.deliverysl.luxurydelivery.order.model.StateOrder;
import com.deliverysl.luxurydelivery.order.repository.CheckoutAttemptRepository;
import com.deliverysl.luxurydelivery.order.repository.CheckoutQuoteRepository;
import com.deliverysl.luxurydelivery.orderline.model.Orderline;
import com.deliverysl.luxurydelivery.product.model.Product;
import com.deliverysl.luxurydelivery.restaurant.model.Restaurant;
import com.deliverysl.luxurydelivery.user.model.Client;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.InstantSource;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.UUID;

@Service
@Profile("postgres")
@Transactional
@RequiredArgsConstructor
class CheckoutPaymentService implements CheckoutPaymentPort {
    private final CheckoutAttemptRepository attempts;
    private final CheckoutQuoteRepository quotes;
    private final CustomerCartService carts;
    private final EntityManager entityManager;
    private final OrderEventOutbox outbox;
    private final JsonMapper json;
    private final InstantSource checkoutTime;

    @Override
    public PaymentTarget prepare(UUID checkoutId) {
        Client client = lockOwner(checkoutId);
        CheckoutAttempt attempt = requireAttempt(checkoutId, client.getId());
        Instant now = checkoutTime.instant().truncatedTo(ChronoUnit.MICROS);
        if (attempt.getStatus() != CheckoutAttempt.Status.PENDING_PAYMENT || !now.isBefore(attempt.getPayBy())) {
            throw conflict("checkout.payment-closed", "El intento ya no admite abrir una sesión de pago.");
        }
        var totals = quote(attempt).getSnapshot().totals();
        attempt.preparePayment(now);
        entityManager.flush(); // PAY can reference this reservation through JDBC in the same transaction.
        return new PaymentTarget(checkoutId, attempt.getPaymentReference(), totals.totalMinor(), totals.currency(),
                attempt.getPayBy());
    }

    @Override
    public void expire(UUID checkoutId, UUID paymentReference) {
        Client client = lockOwner(checkoutId);
        CheckoutAttempt attempt = requireAttempt(checkoutId, client.getId());
        requirePaymentReference(attempt, paymentReference);
        if (attempt.getStatus() == CheckoutAttempt.Status.EXPIRED) {
            return;
        }
        if (attempt.getStatus() != CheckoutAttempt.Status.PENDING_PAYMENT) {
            throw conflict("checkout.payment-closed", "El intento ya tiene un resultado incompatible con la caducidad.");
        }
        attempt.expireFromProvider();
    }

    @Override
    public Confirmation confirm(VerifiedCapture result) {
        Client client = lockOwner(result.checkoutId());
        CheckoutAttempt attempt = requireAttempt(result.checkoutId(), client.getId());
        requirePaymentReference(attempt, result.paymentReference());

        Instant capturedAt = result.capturedAt().truncatedTo(ChronoUnit.MICROS);
        var evidence = new CheckoutAttempt.Capture(result.chargeReference(), capturedAt, result.amountMinor(),
                result.currency());
        if (attempt.getCapture() != null) {
            if (!attempt.getCapture().equals(evidence)) {
                throw conflict("checkout.capture-conflict", "El intento ya tiene otra captura registrada.");
            }
            return confirmation(attempt);
        }

        CheckoutQuote quote = quote(attempt);
        var totals = quote.getSnapshot().totals();
        if (result.amountMinor() != totals.totalMinor() || !result.currency().equals(totals.currency())) {
            throw conflict("checkout.amount-mismatch", "El importe o moneda de la captura no coincide con la cotización.");
        }
        Instant now = checkoutTime.instant().truncatedTo(ChronoUnit.MICROS);
        if (attempt.getStatus() != CheckoutAttempt.Status.PENDING_PAYMENT
                || capturedAt.isBefore(attempt.getPaymentRequestedAt().truncatedTo(ChronoUnit.SECONDS))
                || capturedAt.isAfter(now)) {
            throw conflict("checkout.capture-invalid", "La captura no es compatible con el estado o fecha del intento.");
        }

        if (!capturedAt.isBefore(attempt.getPayBy()) || !now.isBefore(quote.getStartsAt())) {
            attempt.applyCapture(evidence, null);
            return confirmation(attempt);
        }

        Order order = createOrder(client, attempt, quote, now);
        attempt.applyCapture(evidence, order.getId());
        carts.consumeIfCurrent(client, attempt.getCartRevision());
        outbox.append(new com.deliverysl.luxurydelivery.events.OrderEvent(UUID.randomUUID(), "order.created",
                1, order.getId().toString(), order.getVersion(), 1, now, attempt.getId(),
                json.createObjectNode().put("state", StateOrder.PENDING.name())));
        return confirmation(attempt);
    }

    private Order createOrder(Client client, CheckoutAttempt attempt, CheckoutQuote quote, Instant now) {
        var snapshot = quote.getSnapshot();
        var address = snapshot.address();
        var totals = snapshot.totals();
        var order = Order.builder()
                .client(client)
                .restaurant(entityManager.getReference(Restaurant.class, quote.getRestaurantId()))
                .stateOrder(StateOrder.PENDING)
                .paymentStatus(PaymentStatus.CAPTURED)
                .verifiedPayment(true)
                .checkoutId(attempt.getId())
                .checkoutFingerprint(attempt.getFingerprint())
                .createDate(now)
                .acceptBy(now.plus(10, ChronoUnit.MINUTES))
                .estimatedFrom(quote.getStartsAt())
                .estimatedUntil(quote.getEndsAt())
                .pickupAddress(snapshot.pickupAddress())
                .deliveryStreet(address.street())
                .deliveryCity(address.city())
                .deliveryPostalCode(address.postalCode())
                .deliveryInstructions(address.instructions())
                .subtotal(euros(totals.subtotalMinor()))
                .deliveryFee(euros(totals.deliveryFeeMinor()))
                .total(euros(totals.totalMinor()))
                .currency(totals.currency())
                .build();
        for (var line : snapshot.lines()) {
            order.addOrderline(Orderline.builder()
                    .product(entityManager.getReference(Product.class, line.productId()))
                    .productName(line.name()).quantity(line.quantity())
                    .unitPrice(euros(line.unitPriceMinor())).subtotal(euros(line.subtotalMinor()))
                    .allergenNames(new ArrayList<>(line.allergens()))
                    .build());
        }
        order.addEvent(OrderEvent.builder().action(OrderAction.CREATED)
                .stateAfter(StateOrder.PENDING).paymentAfter(PaymentStatus.CAPTURED)
                .requestId(attempt.getId()).occurredAt(now).build());
        entityManager.persist(order);
        return order;
    }

    private Client lockOwner(UUID checkoutId) {
        // Read only the owner ID before locking; read the mutable attempt after taking the cart writers' lock.
        Long clientId = attempts.findClientId(checkoutId).orElseThrow(this::notFound);
        return entityManager.find(Client.class, clientId, LockModeType.PESSIMISTIC_WRITE);
    }

    private CheckoutAttempt requireAttempt(UUID id, Long clientId) {
        return attempts.findByIdAndClientId(id, clientId).orElseThrow(this::notFound);
    }

    private static void requirePaymentReference(CheckoutAttempt attempt, UUID paymentReference) {
        if (paymentReference == null || !paymentReference.equals(attempt.getPaymentReference())) {
            throw conflict("checkout.payment-mismatch", "El resultado no corresponde a la referencia de este intento.");
        }
    }

    private CheckoutQuote quote(CheckoutAttempt attempt) {
        return quotes.findByIdAndClientId(attempt.getQuoteId(), attempt.getClientId()).orElseThrow(this::notFound);
    }

    private OrderWorkflowException notFound() {
        return new OrderWorkflowException(HttpStatus.NOT_FOUND, "checkout.not-found", "No se ha encontrado el intento.");
    }

    private static BigDecimal euros(long amountMinor) {
        return BigDecimal.valueOf(amountMinor, 2);
    }

    private static Confirmation confirmation(CheckoutAttempt attempt) {
        return new Confirmation(attempt.getOrderId(), attempt.getRefundStatus() == CheckoutAttempt.RefundStatus.REFUND_PENDING);
    }

    private static OrderWorkflowException conflict(String code, String message) {
        return new OrderWorkflowException(HttpStatus.CONFLICT, code, message);
    }
}
