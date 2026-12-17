package com.deliverysl.luxurydelivery.payment;

import com.deliverysl.luxurydelivery.coverage.service.VerifiedDeliveryCoverage.VerifiedPoint;
import com.deliverysl.luxurydelivery.geo.service.VerifiedAddressResolver;
import com.deliverysl.luxurydelivery.geo.service.VerifiedAddressResolver.VerifiedAddress;
import com.deliverysl.luxurydelivery.order.dto.OrderCommand;
import com.deliverysl.luxurydelivery.order.model.OrderAction;
import com.deliverysl.luxurydelivery.order.service.CheckoutPaymentPort;
import com.deliverysl.luxurydelivery.order.service.CheckoutPaymentPort.VerifiedCapture;
import com.deliverysl.luxurydelivery.order.service.CheckoutRefundPort;
import com.deliverysl.luxurydelivery.order.service.OrderService;
import com.deliverysl.luxurydelivery.security.jwt.access.JwtProvider;
import com.deliverysl.luxurydelivery.user.model.UserRole;
import com.deliverysl.luxurydelivery.user.repository.UserRepository;
import com.stripe.StripeClient;
import com.stripe.exception.ApiConnectionException;
import com.stripe.exception.StripeException;
import com.stripe.net.HttpClient;
import com.stripe.net.HttpHeaders;
import com.stripe.net.StripeRequest;
import com.stripe.net.StripeResponse;
import com.stripe.net.Webhook;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@EnabledIfSystemProperty(named = "pay02.postgres.tests", matches = "true")
@ActiveProfiles({"postgres", "stripe-sandbox"})
@SpringBootTest(properties = {
        "jwt.secret=local-test-signing-key-not-for-runtime",
        "delivery.payments.stripe.mode=test",
        "delivery.payments.stripe.api-key=sk_test_fixture",
        "delivery.payments.stripe.webhook-secret=whsec_fixture",
        "delivery.payments.stripe.account-id=acct_fixture",
        "delivery.payments.stripe.return-base-url=https://return.example.test/checkout",
        "delivery.payments.stripe.poll-delay-ms=3600000"
})
@AutoConfigureMockMvc
class PostgresStripeCheckoutTests {
    private static final String CHECKOUTS = "/api/v1/checkouts";
    private static final String CREATE_PATH = "/v1/checkout/sessions";
    private static final String ACCOUNT = "acct_fixture";
    private static final String SECRET = "whsec_fixture";
    private static final Instant START = Instant.parse("2030-01-15T12:00:00Z");
    private static final AtomicReference<Instant> NOW = new AtomicReference<>(START);
    private static final Clock CLOCK = new Clock() {
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(instant(), zone); }
        @Override public Instant instant() { return NOW.get(); }
    };

    @Autowired private JdbcClient jdbc;
    @Autowired private MockMvc mvc;
    @Autowired private JwtProvider jwt;
    @Autowired private UserRepository users;
    @Autowired private JsonMapper json;
    @Autowired private StripeCheckoutWorker worker;
    @Autowired private StripeCheckoutAdapter stripe;
    @Autowired private Transport transport;
    @Autowired private CheckoutPaymentPort orders;
    @Autowired private CheckoutRefundPort orderRefunds;
    @Autowired private OrderService orderService;
    @Autowired private StripeRefundWorker refunds;
    @Autowired private TransactionTemplate transactions;
    @MockitoBean private VerifiedAddressResolver addresses;

    private long clientId;
    private String bearer;
    private UUID revision;
    private UUID addressId;
    private UUID quoteId;
    private UUID key;

    @BeforeEach
    void setUp() throws Exception {
        NOW.set(START);
        transport.requests.clear();
        transport.reply = Transport::unexpected;
        clientId = createClient();
        bearer = token(clientId);
        long restaurant = jdbc.sql("""
                INSERT INTO restaurant (name, active, rating, delivery_accepting_orders, delivery_postal_code, delivery_pickup_address)
                VALUES ('PAY test', true, 0, true, '41000', 'Origen de prueba') RETURNING id
                """).query(Long.class).single();
        long category = jdbc.sql("""
                INSERT INTO category (name, active, no_category, restaurant_id)
                VALUES ('Carta PAY', true, false, :restaurant) RETURNING id
                """).param("restaurant", restaurant).query(Long.class).single();
        long product = jdbc.sql("""
                INSERT INTO product (name, description, price, active, category_id)
                VALUES ('Plato de prueba', 'Receta de prueba', 10.90, true, :category) RETURNING id
                """).param("category", category).query(Long.class).single();
        jdbc.sql("INSERT INTO food VALUES (:id, 100, 'FULL')").param("id", product).update();
        jdbc.sql("INSERT INTO delivery_policy (restaurant_id, time_zone) VALUES (:id, 'UTC')")
                .param("id", restaurant).update();
        jdbc.sql("INSERT INTO delivery_opening VALUES (:id, 2, '00:00', '00:00')")
                .param("id", restaurant).update();
        jdbc.sql("""
                INSERT INTO delivery_zone (restaurant_id, priority, area, fee, minimum_subtotal, lead_minutes)
                VALUES (:id, 1, public.ST_Multi(public.ST_GeomFromText('POLYGON((0 0,4 0,4 4,0 4,0 0))', 4326)),
                        2.50, 0, 40)
                """).param("id", restaurant).update();
        revision = id(postJson("/cart/items", Map.of("restaurantId", restaurant, "productId", product))
                .andExpect(status().isOk()), "revision");
        addressId = UUID.randomUUID();
        when(addresses.resolve(addressId, clientId)).thenReturn(Optional.of(
                new VerifiedAddress(addressId, "Dirección de prueba", "Localidad de prueba", "41000", null,
                        new VerifiedPoint(2, 1))));
        quoteId = quote();
        key = UUID.randomUUID();
    }

    @AfterEach
    void removeThisClientsPaymentWork() {
        jdbc.sql("""
                DELETE FROM stripe_refund_history
                WHERE checkout_id IN (SELECT id FROM checkout_attempt WHERE client_id = :client)
                """).param("client", clientId).update();
        jdbc.sql("""
                DELETE FROM stripe_refund_operation
                WHERE checkout_id IN (SELECT id FROM checkout_attempt WHERE client_id = :client)
                """).param("client", clientId).update();
        jdbc.sql("""
                DELETE FROM stripe_checkout_payment
                WHERE checkout_id IN (SELECT id FROM checkout_attempt WHERE client_id = :client)
                """).param("client", clientId).update();
    }

    @Test
    void concurrentCreationAndLostResponseKeepOneOperationAndRecoverTheUrlForTheOwner() throws Exception {
        UUID checkout = start();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        transport.reply = request -> {
            assertThat(request.url().getPath()).isEqualTo(CREATE_PATH);
            assertThat(paymentInstant(checkout, "first_submitted_at")).isEqualTo(START);
            entered.countDown();
            await(release);
            throw new ApiConnectionException("simulated lost create response");
        };
        try (var pool = Executors.newSingleThreadExecutor()) {
            var first = pool.submit(worker::runNext);
            try {
                await(entered);
                restartedWorker(orders).runNext();
                assertThat(transport.creates()).hasSize(1);
            } finally {
                release.countDown();
            }
            first.get(10, TimeUnit.SECONDS);
        }
        assertThat(lastFailure(checkout)).isEqualTo("CREATE_UNCERTAIN");
        assertThat(ordersFor(checkout)).isZero();
        assertThat(transport.creates()).hasSize(1);

        NOW.set(START.plusSeconds(5));
        makeDue(checkout);
        transport.reply = request -> response(session(checkout, "open", "unpaid", "null"));
        restartedWorker(orders).runNext();
        assertThat(transport.creates()).hasSize(2).allSatisfy(request -> {
            assertThat(request.headers().firstValue("Idempotency-Key")).contains("checkout-session:v1:" + checkout);
            assertThat(request.content().stringContent()).isEqualTo(transport.creates().getFirst().content().stringContent());
        });
        assertThat(paymentInstant(checkout, "first_submitted_at")).isEqualTo(START);
        read(bearer, checkout).andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.paymentUrl").value(url(checkout)));
        postCheckout(key).andExpect(status().isOk()).andExpect(jsonPath("$.paymentUrl").value(url(checkout)));
        read(token(createClient()), checkout).andExpect(status().isNotFound());
    }

    @Test
    void inboxCommitsBeforeAckAndRetriedOrdKeepsTheFirstVerificationAfterTheDeadline() throws Exception {
        UUID checkout = start();
        open(checkout);
        String payload = notice(checkout, "evt_same_", "checkout.session.completed");
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> signedWebhook(payload).andReturn().getResponse().getStatus());
            var second = pool.submit(() -> signedWebhook(payload).andReturn().getResponse().getStatus());
            assertThat(List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS)))
                    .containsExactly(204, 204);
        }
        assertThat(noticeCount(checkout)).isOne();
        webhook(payload.strip(), sign(payload)).andExpect(status().isBadRequest());
        assertThat(noticeCount(checkout)).isOne();
        assertThat(ordersFor(checkout)).isZero();

        Instant verifiedAt = START.plusSeconds(599);
        NOW.set(verifiedAt);
        transport.reply = request -> response(session(checkout, "complete", "paid", intent(checkout)));
        CheckoutPaymentPort rollback = mock(CheckoutPaymentPort.class, delegatesTo(orders));
        doAnswer(call -> {
            transactions.executeWithoutResult(tx -> {
                orders.confirm(call.getArgument(0, VerifiedCapture.class));
                tx.setRollbackOnly();
            });
            throw new IllegalStateException("simulated crash after ORD rollback");
        }).when(rollback).confirm(any());
        makeDue(checkout);
        restartedWorker(rollback).runNext();
        assertThat(paymentInstant(checkout, "verified_at")).isEqualTo(verifiedAt);
        assertThat(ordersFor(checkout)).isZero();
        assertThat(outboxFor(checkout)).isZero();

        signedWebhook(notice(checkout, "evt_late_delivery_", "checkout.session.expired"))
                .andExpect(status().isNoContent());
        NOW.set(START.plusSeconds(601));
        transport.requests.clear();
        transport.reply = Transport::unexpected;
        CheckoutPaymentPort loseLocalAck = mock(CheckoutPaymentPort.class, delegatesTo(orders));
        doAnswer(call -> {
            orders.confirm(call.getArgument(0, VerifiedCapture.class));
            throw new IllegalStateException("simulated crash after ORD commit");
        }).when(loseLocalAck).confirm(any());
        makeDue(checkout);
        restartedWorker(loseLocalAck).runNext();
        assertThat(ordersFor(checkout)).isOne();

        makeDue(checkout);
        restartedWorker(orders).runNext();
        assertThat(transport.requests).isEmpty();
        assertThat(ordersFor(checkout)).isOne();
        assertThat(outboxFor(checkout)).isOne();
        assertThat(jdbc.sql("SELECT captured_at FROM checkout_attempt WHERE id = :id").param("id", checkout)
                .query(OffsetDateTime.class).single().toInstant()).isEqualTo(verifiedAt);
        read(bearer, checkout).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED")).andExpect(jsonPath("$.paymentUrl").doesNotHaveJsonPath());
    }

    @Test
    void expiredLeaseWithoutSessionKeepsTheReservationAndAWebhookRecoversALateCharge() throws Exception {
        UUID checkout = start();
        // A worker claimed the create, then died without ever saving the provider's possible response.
        new StripePaymentStore(jdbc).claim(ACCOUNT, NOW.get()).orElseThrow();
        restartedWorker(orders).runNext();
        assertThat(transport.requests).isEmpty();
        expireLease(checkout);
        NOW.set(START.plusSeconds(601));
        restartedWorker(orders).runNext();
        assertThat(lastFailure(checkout)).isEqualTo("RECONCILIATION_REQUIRED");
        assertThat(transport.requests).isEmpty();
        quoteId = quote();
        postCheckout(UUID.randomUUID()).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("checkout.revision-in-use"));

        signedWebhook(notice(checkout, "evt_recovered_", "checkout.session.completed"))
                .andExpect(status().isNoContent());
        transport.reply = request -> {
            assertThat(request.url().getPath()).isEqualTo(CREATE_PATH + "/" + sessionId(checkout));
            return response(session(checkout, "complete", "paid", intent(checkout)));
        };
        makeDue(checkout);
        restartedWorker(orders).runNext();
        assertThat(transport.creates()).isEmpty();
        assertThat(paymentInstant(checkout, "first_submitted_at")).isEqualTo(START);
        assertThat(paymentInstant(checkout, "verified_at")).isEqualTo(NOW.get());
        assertThat(ordersFor(checkout)).isZero();
        assertThat(outboxFor(checkout)).isZero();
        read(bearer, checkout).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CLOSED_UNFULFILLED"))
                .andExpect(jsonPath("$.refundStatus").value("REFUND_PENDING"));
    }

    @Test
    void retriesAnAmbiguousExpiryWithTheSameKeyAndOnlyReleasesAfterCanonicalExpiry() throws Exception {
        UUID checkout = start();
        open(checkout);
        signedWebhook(notice(checkout, "evt_expiry_", "checkout.session.expired"))
                .andExpect(status().isNoContent());
        NOW.set(START.plusSeconds(599));
        makeDue(checkout);
        worker.runNext();
        assertThat(transport.expirations()).isEmpty();
        read(bearer, checkout).andExpect(jsonPath("$.paymentUrl").value(url(checkout)));

        NOW.set(START.plusSeconds(600));
        transport.reply = request -> response(isExpiration(request)
                ? session(checkout, "expired", "unpaid", "null")
                : session(checkout, "open", "unpaid", "null"));
        makeDue(checkout);
        worker.runNext();
        read(bearer, checkout).andExpect(jsonPath("$.status").value("PENDING_PAYMENT"))
                .andExpect(jsonPath("$.paymentUrl").doesNotHaveJsonPath());
        assertThat(lastFailure(checkout)).isEqualTo("EXPIRY_UNCERTAIN");
        quoteId = quote();
        postCheckout(UUID.randomUUID()).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("checkout.revision-in-use"));

        var expiredAtStripe = new AtomicBoolean();
        transport.reply = request -> {
            if (isExpiration(request)) {
                expiredAtStripe.set(true);
                throw new ApiConnectionException("simulated lost expiration response");
            }
            return response(session(checkout, expiredAtStripe.get() ? "expired" : "open", "unpaid", "null"));
        };
        makeDue(checkout);
        restartedWorker(orders).runNext();
        assertThat(transport.expirations()).hasSize(2).allSatisfy(request -> {
            assertThat(request.url().getPath()).isEqualTo(CREATE_PATH + "/" + sessionId(checkout) + "/expire");
            assertThat(request.headers().firstValue("Idempotency-Key"))
                    .contains("checkout-expire:v1:" + sessionId(checkout));
        });
        read(bearer, checkout).andExpect(jsonPath("$.status").value("EXPIRED"));
        assertThat(ordersFor(checkout)).isZero();
        key = UUID.randomUUID();
        assertThat(start()).isNotEqualTo(checkout);
        assertThat(transport.creates()).hasSize(1);
    }

    @Test
    void captureWinningTheExpiryRaceIsRecordedWithoutCreatingAnOrder() throws Exception {
        UUID checkout = start();
        open(checkout);
        NOW.set(START.plusSeconds(600));
        var captureWon = new AtomicBoolean();
        transport.reply = request -> {
            if (isExpiration(request)) {
                captureWon.set(true);
                return new StripeResponse(400, HttpHeaders.of(Map.of("Request-Id", List.of("req_fixture"))),
                        """
                        {"error":{"type":"invalid_request_error","message":"Session is not open"}}
                        """);
            }
            return response(captureWon.get()
                    ? session(checkout, "complete", "paid", intent(checkout))
                    : session(checkout, "open", "unpaid", "null"));
        };
        makeDue(checkout);
        worker.runNext();
        assertThat(transport.expirations()).hasSize(1);
        assertThat(paymentInstant(checkout, "verified_at")).isEqualTo(NOW.get());
        assertThat(ordersFor(checkout)).isZero();
        assertThat(outboxFor(checkout)).isZero();
        read(bearer, checkout).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CLOSED_UNFULFILLED"))
                .andExpect(jsonPath("$.refundStatus").value("REFUND_PENDING"));
    }

    @Test
    void firstLeaseAtTheDeadlineCanBeRecoveredAndReleasedWithoutSubmitting() throws Exception {
        UUID checkout = start();
        NOW.set(START.plusSeconds(600));
        var abandoned = new StripePaymentStore(jdbc).claim(ACCOUNT, NOW.get()).orElseThrow();
        assertThat(abandoned.firstSubmittedAt()).isNull();
        restartedWorker(orders).runNext();
        read(bearer, checkout).andExpect(jsonPath("$.status").value("PENDING_PAYMENT"));

        expireLease(checkout);
        restartedWorker(orders).runNext();
        assertThat(transport.requests).isEmpty();
        read(bearer, checkout).andExpect(jsonPath("$.status").value("EXPIRED"));
        assertThat(ordersFor(checkout)).isZero();
        quoteId = quote();
        key = UUID.randomUUID();
        assertThat(start()).isNotEqualTo(checkout);
    }

    private static boolean isExpiration(StripeRequest request) {
        return "POST".equals(request.method().name()) && request.url().getPath().endsWith("/expire");
    }

    @Test
    void recoversALateRefundByChargeAfterLostResponseAndReplaysTheProjectionWithoutStripe() throws Exception {
        UUID checkout = captureForRefund(true);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        transport.reply = request -> {
            if (isRefundPost(request)) {
                entered.countDown();
                await(release);
                throw new ApiConnectionException("simulated lost refund response");
            }
            return refundResponse(request, checkout, null);
        };
        try (var pool = Executors.newSingleThreadExecutor()) {
            var first = pool.submit(refunds::runNext);
            try {
                await(entered);
                refundWorker(orderRefunds).runNext();
                assertThat(refundPosts()).hasSize(1);
            } finally {
                release.countDown();
            }
            first.get(10, TimeUnit.SECONDS);
        }
        assertRefundStatus(checkout, "REFUND_PENDING");
        assertThat(refundHistory(checkout)).containsExactly("REQUESTED", "SUBMISSION_RESERVED", "CREATE_UNCERTAIN");
        var post = refundPosts().getFirst();
        assertThat(post.headers().firstValue("Idempotency-Key")).contains("checkout-refund:v1:" + checkout);
        assertThat(URLDecoder.decode(post.content().stringContent(), StandardCharsets.UTF_8)).contains(
                "charge=ch_" + checkout, "amount=1340",
                "metadata[luxury_refund_operation]=checkout-refund:v1:" + checkout);

        makeRefundDue(checkout);
        transport.reply = request -> refundResponse(request, checkout, "pending");
        refundWorker(orderRefunds).runNext();
        assertRefundStatus(checkout, "REFUND_PENDING");
        assertThat(refundHistory(checkout)).endsWith("REFUND_LINKED", "PENDING");

        CheckoutRefundPort interrupted = mock(CheckoutRefundPort.class, delegatesTo(orderRefunds));
        doAnswer(call -> {
            orderRefunds.apply(call.getArgument(0));
            throw new IllegalStateException("simulated restart after ORD committed");
        }).when(interrupted).apply(any());
        makeRefundDue(checkout);
        transport.reply = request -> refundResponse(request, checkout, "succeeded");
        refundWorker(interrupted).runNext();
        assertThat(refundPosts()).hasSize(1);

        transport.requests.clear();
        transport.reply = Transport::unexpected;
        makeRefundDue(checkout);
        refundWorker(orderRefunds).runNext();
        assertThat(transport.requests).isEmpty();
        assertRefundStatus(checkout, "REFUNDED");
        assertThat(ordersFor(checkout)).isZero();
        assertThat(refundHistory(checkout)).endsWith("SUCCEEDED", "LOCAL_ERROR", "PROJECTED");
    }

    @Test
    void kitchenDeadlineProjectsTheCanonicalRefundAndAddsOneOrderHistoryEntry() throws Exception {
        UUID checkout = captureForRefund(false);
        NOW.set(START.plusSeconds(600));
        orderService.expireDueOrders();
        assertRefundStatus(checkout, "REFUND_PENDING");
        transport.reply = request -> isRefundPost(request) ? response(refund(checkout, "succeeded"))
                : request.url().getPath().equals(refundPath(checkout)) ? response(refund(checkout, "pending"))
                : refundResponse(request, checkout, null);
        refunds.runNext();
        assertRefundStatus(checkout, "REFUND_PENDING");
        assertThat(orderPayment(checkout)).isEqualTo("REFUND_PENDING");

        makeRefundDue(checkout);
        transport.reply = request -> refundResponse(request, checkout, "succeeded");
        refunds.runNext();
        refunds.runNext();
        assertRefundStatus(checkout, "REFUNDED");
        assertThat(refundPosts()).hasSize(1);
        assertThat(orderPayment(checkout)).isEqualTo("REFUNDED");
        assertThat(jdbc.sql("""
                SELECT e.action FROM order_event e JOIN orders o ON o.id = e.order_id
                WHERE o.checkout_id = :id ORDER BY e.id
                """).param("id", checkout).query(String.class).list())
                .containsExactly("CREATED", "CANCEL", "CONFIRM_REFUND");
        assertThat(refundHistory(checkout)).containsExactly(
                "REQUESTED", "SUBMISSION_RESERVED", "REFUND_LINKED", "PENDING", "SUCCEEDED", "PROJECTED");
    }

    @Test
    void retriesTheSameRefundKeyInWindowAndOnlyReadsAfterTheWindowCloses() throws Exception {
        UUID checkout = captureForRefund(true);
        transport.reply = request -> {
            if (isRefundPost(request)) throw new ApiConnectionException("simulated uncertain result");
            return refundResponse(request, checkout, null);
        };
        refunds.runNext();
        NOW.set(NOW.get().plusSeconds(60));
        makeRefundDue(checkout);
        refundWorker(orderRefunds).runNext();
        assertThat(refundPosts()).hasSize(2).allSatisfy(post -> {
            assertThat(post.headers().firstValue("Idempotency-Key")).contains("checkout-refund:v1:" + checkout);
            assertThat(post.content().stringContent()).isEqualTo(refundPosts().getFirst().content().stringContent());
        });

        NOW.set(NOW.get().plusSeconds(23 * 3600));
        makeRefundDue(checkout);
        refundWorker(orderRefunds).runNext();
        assertThat(refundPosts()).hasSize(2);
        assertRefundStatus(checkout, "REFUND_PENDING");
        assertThat(refundHistory(checkout)).endsWith("RECONCILIATION_REQUIRED");

        makeRefundDue(checkout);
        transport.reply = request -> refundResponse(request, checkout, "failed");
        refundWorker(orderRefunds).runNext();
        assertRefundStatus(checkout, "REFUND_FAILED");
        assertThat(refundPosts()).hasSize(2);
        assertThat(refundHistory(checkout)).endsWith("REFUND_LINKED", "FAILED", "PROJECTED");
    }

    @Test
    void aForeignOrPartialRefundOnTheChargeNeverStartsASecondRefund() throws Exception {
        UUID checkout = captureForRefund(true);
        transport.reply = request -> request.url().getPath().equals("/v1/refunds")
                ? response(refundList(refund(checkout, "pending").replace("\"amount\":1340", "\"amount\":200")))
                : refundResponse(request, checkout, null);
        refunds.runNext();
        assertThat(refundPosts()).isEmpty();
        assertRefundStatus(checkout, "REFUND_PENDING");
        assertThat(refundHistory(checkout)).containsExactly("REQUESTED", "MISMATCH");
    }

    @Test
    void manualCancellationDoesNotEnqueueARefundInThisCut() throws Exception {
        UUID checkout = captureForRefund(false);
        var order = jdbc.sql("SELECT id, version FROM orders WHERE checkout_id = :id")
                .param("id", checkout).query().singleRow();
        orderService.act(users.findById(clientId).orElseThrow(), (Long) order.get("id"),
                new OrderCommand(UUID.randomUUID(), (Long) order.get("version"), OrderAction.CANCEL,
                        null, "Cancelación voluntaria de prueba.", null));
        assertRefundStatus(checkout, "REFUND_PENDING");

        transport.requests.clear();
        transport.reply = Transport::unexpected;
        refunds.runNext();
        assertThat(transport.requests).isEmpty();
        assertThat(refundHistory(checkout)).isEmpty();
    }

    private UUID captureForRefund(boolean late) throws Exception {
        UUID checkout = start();
        open(checkout);
        if (late) NOW.set(START.plusSeconds(600));
        transport.reply = request -> response(session(checkout, "complete", "paid", intent(checkout)));
        makeDue(checkout);
        worker.runNext();
        return checkout;
    }

    private StripeRefundWorker refundWorker(CheckoutRefundPort port) {
        return new StripeRefundWorker(new StripeRefundStore(jdbc), stripe, port, CLOCK);
    }

    private void assertRefundStatus(UUID checkout, String expected) throws Exception {
        read(bearer, checkout).andExpect(status().isOk()).andExpect(jsonPath("$.refundStatus").value(expected));
    }

    private void makeRefundDue(UUID checkout) {
        jdbc.sql("UPDATE stripe_refund_operation SET next_attempt_at = clock_timestamp() WHERE checkout_id = :id")
                .param("id", checkout).update();
    }

    private List<String> refundHistory(UUID checkout) {
        return jdbc.sql("SELECT detail FROM stripe_refund_history WHERE checkout_id = :id ORDER BY id")
                .param("id", checkout).query(String.class).list();
    }

    private String orderPayment(UUID checkout) {
        return jdbc.sql("SELECT payment_status FROM orders WHERE checkout_id = :id")
                .param("id", checkout).query(String.class).single();
    }

    private List<StripeRequest> refundPosts() {
        return transport.requests.stream().filter(PostgresStripeCheckoutTests::isRefundPost).toList();
    }

    private static boolean isRefundPost(StripeRequest request) {
        return "POST".equals(request.method().name()) && "/v1/refunds".equals(request.url().getPath());
    }

    private static StripeResponse refundResponse(StripeRequest request, UUID checkout, String status) {
        String path = request.url().getPath();
        if (path.equals("/v1/charges/ch_" + checkout)) {
            return response("""
                    {"object":"charge","id":"ch_%s","livemode":false,"paid":true,"captured":true,"status":"succeeded",
                     "payment_intent":"pi_%s","amount":1340,"amount_captured":1340,"amount_refunded":0,"currency":"eur"}
                    """.formatted(checkout, checkout));
        }
        if (path.equals("/v1/refunds") && !isRefundPost(request)) {
            return response(refundList(status == null ? "" : refund(checkout, status)));
        }
        if (path.equals(refundPath(checkout)) && status != null) {
            return response(refund(checkout, status));
        }
        return Transport.unexpected(request);
    }

    private static String refundList(String entries) {
        return """
                {"object":"list","data":[%s],"has_more":false,"url":"/v1/refunds"}
                """.formatted(entries);
    }

    private static String refundPath(UUID checkout) {
        return "/v1/refunds/re_" + checkout;
    }

    private static String refund(UUID checkout, String status) {
        return """
                {"object":"refund","id":"re_%1$s","charge":"ch_%1$s","payment_intent":"pi_%1$s","amount":1340,
                 "currency":"eur","status":"%2$s","metadata":{"luxury_refund_operation":"checkout-refund:v1:%1$s"}}
                """.formatted(checkout, status);
    }

    private void open(UUID checkout) {
        transport.reply = request -> response(session(checkout, "open", "unpaid", "null"));
        worker.runNext();
    }

    private StripeCheckoutWorker restartedWorker(CheckoutPaymentPort paymentPort) {
        return new StripeCheckoutWorker(new StripePaymentStore(jdbc), stripe, paymentPort, CLOCK);
    }

    private long createClient() {
        long id = jdbc.sql("INSERT INTO usuario (username, active) VALUES (:name, true) RETURNING id")
                .param("name", UUID.randomUUID().toString()).query(Long.class).single();
        jdbc.sql("INSERT INTO client (id) VALUES (:id)").param("id", id).update();
        jdbc.sql("INSERT INTO user_roles VALUES (:id, :role)").param("id", id)
                .param("role", UserRole.CLIENT.ordinal()).update();
        return id;
    }

    private String token(long id) {
        return "Bearer " + jwt.generateToken(users.findById(id).orElseThrow());
    }

    private UUID quote() throws Exception {
        return id(postJson("/api/v1/quotes", Map.of("cartRevision", revision, "addressId", addressId))
                .andExpect(status().isCreated()), "quoteId");
    }

    private UUID start() throws Exception {
        return id(postCheckout(key).andExpect(status().isCreated())
                .andExpect(jsonPath("$.paymentUrl").doesNotHaveJsonPath()), "checkoutId");
    }

    private ResultActions postCheckout(UUID key) throws Exception {
        return mvc.perform(post(CHECKOUTS).header(AUTHORIZATION, bearer).header("Idempotency-Key", key)
                .contentType(APPLICATION_JSON).content(json.writeValueAsBytes(Map.of("quoteId", quoteId, "cartRevision", revision))));
    }

    private ResultActions postJson(String path, Object body) throws Exception {
        return mvc.perform(post(path).header(AUTHORIZATION, bearer).contentType(APPLICATION_JSON)
                .content(json.writeValueAsBytes(body)));
    }

    private ResultActions read(String token, UUID id) throws Exception {
        return mvc.perform(get(CHECKOUTS + "/{id}", id).header(AUTHORIZATION, token));
    }

    private UUID id(ResultActions response, String field) throws Exception {
        return UUID.fromString(json.readTree(response.andReturn().getResponse().getContentAsByteArray()).get(field).asText());
    }

    private ResultActions signedWebhook(String body) throws Exception {
        return webhook(body, sign(body));
    }

    private static String sign(String body) throws Exception {
        return Webhook.Signature.generateSignatureHeader(body, SECRET, NOW.get().getEpochSecond());
    }

    private ResultActions webhook(String body, String sig) throws Exception {
        return mvc.perform(post(StripeWebhookController.PATH).contentType(APPLICATION_JSON)
                .header("Stripe-Signature", sig).content(body));
    }

    private void makeDue(UUID id) {
        jdbc.sql("UPDATE stripe_checkout_payment SET next_attempt_at = clock_timestamp() WHERE checkout_id = :id")
                .param("id", id).update();
    }

    private void expireLease(UUID id) {
        jdbc.sql("UPDATE stripe_checkout_payment SET lease_until = clock_timestamp() WHERE checkout_id = :id")
                .param("id", id).update();
    }

    private String lastFailure(UUID checkout) {
        return jdbc.sql("SELECT last_failure FROM stripe_checkout_payment WHERE checkout_id = :id")
                .param("id", checkout).query(String.class).single();
    }

    private Instant paymentInstant(UUID checkout, String column) {
        return jdbc.sql("SELECT " + column + " FROM stripe_checkout_payment WHERE checkout_id = :id")
                .param("id", checkout).query(OffsetDateTime.class).single().toInstant();
    }

    private long ordersFor(UUID checkout) {
        return jdbc.sql("SELECT count(*) FROM orders WHERE checkout_id = :id").param("id", checkout).query(Long.class).single();
    }

    private long outboxFor(UUID checkout) {
        return jdbc.sql("SELECT count(*) FROM order_event_outbox WHERE envelope->>'correlationId' = :id")
                .param("id", checkout.toString()).query(Long.class).single();
    }

    private long noticeCount(UUID checkout) {
        return jdbc.sql("SELECT count(*) FROM stripe_webhook_inbox WHERE checkout_id = :id")
                .param("id", checkout).query(Long.class).single();
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        }
    }

    private static String sessionId(UUID checkout) {
        return "cs_test_" + checkout;
    }

    private static String url(UUID checkout) {
        return "https://checkout.stripe.com/c/pay/" + sessionId(checkout);
    }

    private static String session(UUID checkout, String status, String paymentStatus, String intent) {
        return """
                {"object":"checkout.session","id":"%s","livemode":false,"mode":"payment","ui_mode":"hosted_page",
                 "client_reference_id":"%s","status":"%s","payment_status":"%s","payment_method_types":["card"],
                 "amount_total":1340,"currency":"eur","payment_intent":%s,"url":"%s"}
                """.formatted(sessionId(checkout), checkout, status, paymentStatus, intent, url(checkout));
    }

    private static String intent(UUID checkout) {
        return """
                {"object":"payment_intent","id":"pi_%s","livemode":false,"status":"succeeded","capture_method":"automatic",
                 "amount":1340,"amount_received":1340,"currency":"eur",
                 "latest_charge":{"object":"charge","id":"ch_%s","livemode":false,"status":"succeeded","paid":true,
                   "captured":true,"amount":1340,"amount_captured":1340,"currency":"eur","payment_intent":"pi_%s",
                   "payment_method_details":{"type":"card"}}}
                """.formatted(checkout, checkout, checkout);
    }

    private static String notice(UUID checkout, String eventPrefix, String type) {
        return """
                {"object":"event","id":"%s","type":"%s","livemode":false,"api_version":"%s",
                 "data":{"object":%s}}
                """.formatted(eventPrefix + checkout, type, StripeCheckoutAdapter.API_VERSION,
                session(checkout, "complete", "paid", "null"));
    }

    private static StripeResponse response(String json) {
        return new StripeResponse(200, HttpHeaders.of(Map.of("Request-Id", List.of("req_fixture"))), json);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TestStripe {
        @Bean @Primary Clock testClock() { return CLOCK; }

        @Bean Transport testStripeTransport() { return new Transport(); }

        @Bean @Primary
        StripeCheckoutAdapter testStripeAdapter(Transport transport) {
            var client = StripeClient.builder().setApiKey("sk_test_fixture").setMaxNetworkRetries(0)
                    .setHttpClient(transport).build();
            return new StripeCheckoutAdapter(client, ACCOUNT, SECRET, URI.create("https://return.example.test/checkout"), CLOCK);
        }
    }

    private static final class Transport extends HttpClient {
        interface Reply { StripeResponse send(StripeRequest request) throws StripeException; }

        private final List<StripeRequest> requests = new CopyOnWriteArrayList<>();
        private volatile Reply reply = Transport::unexpected;

        @Override
        public StripeResponse request(StripeRequest request) throws StripeException {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            requests.add(request);
            if (request.url().getPath().equals("/v1/account")) {
                return response("""
                        {"object":"account","id":"acct_fixture"}
                        """);
            }
            return reply.send(request);
        }

        static StripeResponse unexpected(StripeRequest request) {
            throw new AssertionError("Unexpected Stripe request: " + request.url().getPath());
        }

        List<StripeRequest> creates() {
            return requests.stream().filter(request -> request.url().getPath().equals(CREATE_PATH)).toList();
        }

        List<StripeRequest> expirations() {
            return requests.stream().filter(PostgresStripeCheckoutTests::isExpiration).toList();
        }
    }
}
