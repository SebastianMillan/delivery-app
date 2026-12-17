package com.deliverysl.luxurydelivery.order;

import com.deliverysl.luxurydelivery.coverage.service.VerifiedDeliveryCoverage.VerifiedPoint;
import com.deliverysl.luxurydelivery.events.LocalKafka;
import com.deliverysl.luxurydelivery.events.OrderEvent;
import com.deliverysl.luxurydelivery.events.OrderEventJson;
import com.deliverysl.luxurydelivery.events.OrderEventOutbox;
import com.deliverysl.luxurydelivery.events.OrderEventRelay;
import com.deliverysl.luxurydelivery.geo.service.VerifiedAddressResolver;
import com.deliverysl.luxurydelivery.geo.service.VerifiedAddressResolver.VerifiedAddress;
import com.deliverysl.luxurydelivery.order.exception.OrderWorkflowException;
import com.deliverysl.luxurydelivery.order.service.CheckoutPaymentPort;
import com.deliverysl.luxurydelivery.order.service.CheckoutPaymentPort.PaymentTarget;
import com.deliverysl.luxurydelivery.order.service.CheckoutPaymentPort.VerifiedCapture;
import com.deliverysl.luxurydelivery.order.service.OrderDeadlineWorker;
import com.deliverysl.luxurydelivery.order.service.OrderService;
import com.deliverysl.luxurydelivery.security.jwt.access.JwtProvider;
import com.deliverysl.luxurydelivery.user.model.UserRole;
import com.deliverysl.luxurydelivery.user.repository.UserRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.Mockito.when;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

// DB_URL, DB_USER and DB_PASSWORD must point to an isolated PostGIS database.
@EnabledIfSystemProperty(named = "ord01.postgres.tests", matches = "true")
@ActiveProfiles("postgres")
@SpringBootTest(properties = "jwt.secret=local-test-signing-key-not-for-runtime")
@AutoConfigureMockMvc
class PostgresCheckoutTests {
    private static final Instant NOW = Instant.parse("2030-01-15T12:00:00Z");
    private static final Instant ACCEPT_BY = NOW.plusSeconds(10);
    private static final String QUOTES = "/api/v1/quotes";
    private static final String CHECKOUTS = "/api/v1/checkouts";
    private static final String ZONE = "POLYGON((0 0,4 0,4 4,0 4,0 0))";

    @Autowired private JdbcClient jdbc;
    @Autowired private JwtProvider jwt;
    @Autowired private UserRepository users;
    @Autowired private MockMvc mvc;
    @Autowired private JsonMapper json;
    @Autowired private CheckoutPaymentPort payments;
    @Autowired private OrderEventJson eventJson;
    @Autowired private OrderEventOutbox outbox;
    @Autowired private OrderService orders;
    @Autowired private ApplicationContext application;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private TransactionTemplate transactions;
    @MockitoBean private VerifiedAddressResolver addresses;
    @MockitoBean private InstantSource checkoutTime;

    private long clientId;
    private long restaurantId;
    private long productId;
    private String customer;
    private UUID revision;
    private UUID addressId;

    @BeforeEach
    void setUp() throws Exception {
        when(checkoutTime.instant()).thenReturn(NOW);
        clientId = seedUser(UserRole.CLIENT);
        customer = bearer(clientId);
        restaurantId = jdbc.sql("""
                INSERT INTO restaurant (
                    name, active, rating, delivery_accepting_orders, delivery_postal_code, delivery_pickup_address,
                    delivery_opens_at, delivery_closes_at, delivery_fee, delivery_lead_minutes
                ) VALUES ('ORD fixture', true, 0, true, '41000', 'Origen de prueba', '00:00', '00:00', 2.50, 40)
                RETURNING id
                """).query(Long.class).single();
        long category = jdbc.sql("""
                INSERT INTO category (name, active, no_category, restaurant_id)
                VALUES ('Carta ORD', true, false, :restaurant) RETURNING id
                """).param("restaurant", restaurantId).query(Long.class).single();
        productId = jdbc.sql("""
                INSERT INTO product (name, description, price, active, category_id)
                VALUES ('Plato de prueba', 'Receta original', 10.90, true, :category) RETURNING id
                """).param("category", category).query(Long.class).single();
        jdbc.sql("INSERT INTO food VALUES (:id, 100, 'FULL')").param("id", productId).update();
        jdbc.sql("INSERT INTO delivery_policy (restaurant_id, time_zone) VALUES (:id, 'UTC')")
                .param("id", restaurantId).update();
        jdbc.sql("INSERT INTO delivery_opening VALUES (:id, 2, '00:00', '00:00')")
                .param("id", restaurantId).update();
        zone(1);
        editCart();
        revision = editCart();
        addressId = UUID.randomUUID();
        setAddress("Dirección de prueba", new VerifiedPoint(2, 1));
    }

    @Test
    void persistsQuoteAndStartsPendingCheckoutWithoutAnOrderOrPaymentUrl() throws Exception {
        var quote = body(quote().andExpect(status().isCreated())
                .andExpect(jsonPath("$.restaurantId").value(Long.toString(restaurantId)))
                .andExpect(jsonPath("$.expiresAt").value("2030-01-15T12:05:00Z"))
                .andExpect(jsonPath("$.window.startsAt").value("2030-01-15T12:40:00Z"))
                .andExpect(jsonPath("$.totals.currency").value("EUR"))
                .andExpect(jsonPath("$.totals.subtotalMinor").value(2180))
                .andExpect(jsonPath("$.totals.deliveryFeeMinor").value(250))
                .andExpect(jsonPath("$.totals.totalMinor").value(2430)));
        UUID quoteId = id(quote, "quoteId");
        UUID key = UUID.randomUUID();
        var pending = body(start(customer, quoteId, revision, key).andExpect(status().isCreated())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.status").value("PENDING_PAYMENT"))
                .andExpect(jsonPath("$.paymentStatus").value("PENDING"))
                .andExpect(jsonPath("$.refundStatus").value("NONE"))
                .andExpect(jsonPath("$.orderId").value(nullValue()))
                .andExpect(jsonPath("$.paymentUrl").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.payBy").value("2030-01-15T12:10:00Z")));
        assertThat(body(read(customer, id(pending, "checkoutId")).andExpect(status().isOk()))).isEqualTo(pending);
        assertThat(body(start(customer, quoteId, revision, key).andExpect(status().isOk()))).isEqualTo(pending);
        var snapshot = jdbc.sql("SELECT snapshot::text FROM checkout_quote WHERE id = :id")
                .param("id", quoteId).query(String.class).single();
        assertThat(json.readTree(snapshot).at("/lines/0/unitPriceMinor").asLong()).isEqualTo(1090);
        assertThat(json.readTree(snapshot).at("/address/street").asText()).isEqualTo("Dirección de prueba");
        assertThat(jdbc.sql("SELECT count(*) FROM orders WHERE client_id = :client")
                .param("client", clientId).query(Long.class).single()).isZero();
    }

    @Test
    void authenticatesAndScopesQuotesAndCheckoutsToTheCustomer() throws Exception {
        var payload = Map.of("cartRevision", revision, "addressId", addressId);
        mvc.perform(post(QUOTES).contentType(APPLICATION_JSON).content(json.writeValueAsBytes(payload)))
                .andExpect(status().isUnauthorized()).andExpect(content().contentTypeCompatibleWith(APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.traceId", matchesPattern("[0-9a-f]{32}")));
        send(QUOTES, "Bearer invalid", payload).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("auth.session-required"));
        send(QUOTES, bearer(seedUser(UserRole.ADMIN)), payload).andExpect(status().isForbidden());
        send(QUOTES, customer, Map.of("cartRevision", revision, "addressId", UUID.randomUUID()))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("checkout.address-not-found"));

        UUID quoteId = createQuote();
        String otherCustomer = bearer(seedUser(UserRole.CLIENT));
        start(otherCustomer, quoteId, revision, UUID.randomUUID()).andExpect(status().isNotFound());
        UUID checkoutId = id(body(start(customer, quoteId, revision, UUID.randomUUID())
                .andExpect(status().isCreated())), "checkoutId");
        read(otherCustomer, checkoutId).andExpect(status().isNotFound());
        mvc.perform(get(CHECKOUTS + "/invalid-id").header(AUTHORIZATION, customer))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("request.validation-error"));
        send(CHECKOUTS, customer, Map.of("quoteId", quoteId, "cartRevision", revision))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.traceId", matchesPattern("[0-9a-f]{32}")));
    }

    @Test
    void editsLeaveExistingAttemptsRecoverableAndRejectNewStartsForTheOldRevision() throws Exception {
        UUID quoteId = createQuote();
        UUID anotherQuote = createQuote();
        UUID key = UUID.randomUUID();
        var pending = body(start(customer, quoteId, revision, key).andExpect(status().isCreated()));

        UUID newRevision = editCart();
        assertThat(body(start(customer, quoteId, revision, key).andExpect(status().isOk()))).isEqualTo(pending);
        start(customer, anotherQuote, revision, key).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("checkout.key-reused"));
        start(customer, quoteId, newRevision, UUID.randomUUID()).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("quote.revision-mismatch"));
        start(customer, quoteId, revision, UUID.randomUUID()).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("cart.changed"));
        mvc.perform(get("/cart").header(AUTHORIZATION, customer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.revision").value(newRevision.toString()))
                .andExpect(jsonPath("$.items[0].quantity").value(3));
    }

    @Test
    void revalidatesRecipePriceAddressAndTheWinningZoneEvenWithTheSameTariff() throws Exception {
        UUID oldRecipe = createQuote();
        productChange("description = 'Receta revisada'");
        changed(oldRecipe);

        UUID oldPrice = createQuote();
        productChange("price = 11.01");
        changed(oldPrice);

        UUID oldAddress = createQuote();
        setAddress("Dirección rectificada", new VerifiedPoint(2, 1));
        changed(oldAddress);

        UUID oldZone = createQuote();
        zone(2);
        changed(oldZone);

        UUID oldTariff = createQuote();
        jdbc.sql("UPDATE delivery_zone SET fee = 3.25 WHERE restaurant_id = :id AND priority = 2")
                .param("id", restaurantId).update();
        changed(oldTariff);

        UUID knownZone = createQuote();
        setAddress("Destino fuera", new VerifiedPoint(15, 15));
        start(customer, knownZone, revision, UUID.randomUUID()).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("coverage.outside-zone"));
        quote().andExpect(status().isUnprocessableContent());
    }

    @Test
    void distinguishesQuoteExpiryFromPaymentDeadlineAndSafelyReleasesOnlyTheLocalAttempt() throws Exception {
        UUID quoteId = createQuote();
        UUID key = UUID.randomUUID();
        UUID checkoutId = id(body(start(customer, quoteId, revision, key).andExpect(status().isCreated())), "checkoutId");
        when(checkoutTime.instant()).thenReturn(NOW.plusSeconds(300));
        start(customer, quoteId, revision, UUID.randomUUID()).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("quote.expired"));
        read(customer, checkoutId).andExpect(jsonPath("$.status").value("PENDING_PAYMENT"));

        when(checkoutTime.instant()).thenReturn(NOW.plusSeconds(600));
        UUID freshQuote = createQuote();
        start(customer, freshQuote, revision, UUID.randomUUID()).andExpect(status().isCreated());
        start(customer, quoteId, revision, key).andExpect(status().isOk())
                .andExpect(jsonPath("$.checkoutId").value(checkoutId.toString()))
                .andExpect(jsonPath("$.status").value("EXPIRED"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void recordsARefundWithoutAnOperationalOrderWhenPaymentOrFulfillmentIsLate(boolean windowElapsed) throws Exception {
        UUID checkoutId = startCheckout();
        PaymentTarget target = payments.prepare(checkoutId);
        assertThat(payments.prepare(checkoutId)).isEqualTo(target);

        when(checkoutTime.instant()).thenReturn(windowElapsed ? NOW.plusSeconds(2400) : target.payBy());
        read(customer, checkoutId).andExpect(jsonPath("$.status").value("PENDING_PAYMENT"));
        start(customer, createQuote(), revision, UUID.randomUUID()).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("checkout.revision-in-use"));
        VerifiedCapture evidence = capture(target, windowElapsed ? target.payBy().minusSeconds(1) : target.payBy());
        var result = payments.confirm(evidence);
        assertThat(result.orderId()).isNull();
        assertThat(result.refundPending()).isTrue();
        assertThat(payments.confirm(evidence)).isEqualTo(result);
        read(customer, checkoutId).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CLOSED_UNFULFILLED"))
                .andExpect(jsonPath("$.paymentStatus").value("CAPTURED"))
                .andExpect(jsonPath("$.refundStatus").value("REFUND_PENDING"))
                .andExpect(jsonPath("$.orderId").value(nullValue()));
        assertThat(jdbc.sql("""
                SELECT charge_reference, captured_amount_minor, captured_currency
                FROM checkout_attempt WHERE id = :id
                """).param("id", checkoutId).query().singleRow())
                .containsEntry("charge_reference", evidence.chargeReference())
                .containsEntry("captured_amount_minor", 2430L)
                .containsEntry("captured_currency", "EUR");
        assertThat(orderCount(checkoutId)).isZero();
        assertThat(eventCount(checkoutId)).isZero();
        assertCart(revision, 2);
    }

    @Test
    void createsAPaidOrderFromTheFrozenQuoteAndAppendsOneVerifiedEvent() throws Exception {
        long allergen = jdbc.sql("INSERT INTO allergen (name, active) VALUES ('Soja original', true) RETURNING id")
                .query(Long.class).single();
        jdbc.sql("INSERT INTO product_allergen VALUES (:product, :allergen)")
                .param("product", productId).param("allergen", allergen).update();
        UUID checkoutId = startCheckout();
        PaymentTarget target = payments.prepare(checkoutId);
        assertThat(target.amountMinor()).isEqualTo(2430);
        assertThat(target.currency()).isEqualTo("EUR");
        productChange("name = 'Plato nuevo', price = 99.99");
        jdbc.sql("UPDATE allergen SET name = 'Soja nueva' WHERE id = :id").param("id", allergen).update();
        setAddress("Dirección nueva", new VerifiedPoint(2, 1));

        Instant processedAt = target.payBy().plusSeconds(2);
        when(checkoutTime.instant()).thenReturn(processedAt);
        VerifiedCapture evidence = capture(target, target.payBy().minusSeconds(1));
        var result = payments.confirm(evidence);
        assertThat(result.refundPending()).isFalse();
        assertThat(payments.confirm(evidence)).isEqualTo(result);
        assertThat(orderCount(checkoutId)).isOne();
        long orderId = result.orderId();
        read(customer, checkoutId).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.paymentStatus").value("CAPTURED"))
                .andExpect(jsonPath("$.orderId").value(Long.toString(orderId)));
        mvc.perform(get("/orders/{id}", orderId).header(AUTHORIZATION, customer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(24.30))
                .andExpect(jsonPath("$.orderlineDTOList[0].product").value("Plato de prueba"))
                .andExpect(jsonPath("$.orderlineDTOList[0].unitPrice").value(10.90))
                .andExpect(jsonPath("$.orderlineDTOList[0].allergens[0]").value("Soja original"))
                .andExpect(jsonPath("$.deliveryAddress.street").value("Dirección de prueba"))
                .andExpect(jsonPath("$.history[0].action").value("CREATED"))
                .andExpect(jsonPath("$.history.length()").value(1));
        mvc.perform(get("/cart").header(AUTHORIZATION, customer)).andExpect(jsonPath("$.items").isEmpty());
        assertThat(eventCount(checkoutId)).isOne();
        var event = eventJson.read(jdbc.sql("""
                SELECT envelope::text FROM order_event_outbox WHERE aggregate_id = :id
                """).param("id", Long.toString(orderId)).query(String.class).single());
        assertThat(event.eventType()).isEqualTo("order.created");
        assertThat(event.schemaVersion()).isOne();
        assertThat(event.aggregateId()).isEqualTo(Long.toString(orderId));
        assertThat(event.aggregateVersion()).isZero();
        assertThat(event.eventSequence()).isOne();
        assertThat(event.correlationId()).isEqualTo(checkoutId);
        assertThat(event.payload()).isEqualTo(json.createObjectNode().put("state", "PENDING"));
    }

    @Test
    void verifiedCaptureIsVisibleInKitchenWithoutEnablingTheSimulatedPath() throws Exception {
        UUID checkoutId = startCheckout();
        long kitchenOrderId = payments.confirm(capture(payments.prepare(checkoutId), NOW)).orderId();
        var unverifiedOrderIds = jdbc.sql("""
                INSERT INTO orders (version, active, state_order, payment_status, create_date, restaurant_id, client_id)
                VALUES (0, true, 'PENDING', 'AUTHORIZED', '2030-01-15T12:01:00Z', :restaurant, :client),
                       (0, true, 'PENDING', 'CAPTURED', '2030-01-15T12:01:00Z', :restaurant, :client)
                RETURNING id
                """).param("restaurant", restaurantId).param("client", clientId).query(Long.class).list();
        String kitchen = bearer(seedUser(UserRole.EMPLOYEE));

        mvc.perform(get("/api/v1/orders").header(AUTHORIZATION, kitchen).param("view", "KITCHEN")
                        .param("restaurantId", Long.toString(restaurantId)).param("state", "PENDING").param("size", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].orderId").value(Long.toString(kitchenOrderId)))
                .andExpect(jsonPath("$.hasNext").value(false));
        for (Long unverifiedId : unverifiedOrderIds) {
            mvc.perform(get("/api/v1/orders/{id}", unverifiedId).header(AUTHORIZATION, kitchen).param("view", "KITCHEN"))
                    .andExpect(status().isNotFound());
            send("/orders/" + unverifiedId + "/actions", kitchen,
                    Map.of("action", "ACCEPT", "requestId", UUID.randomUUID(), "expectedVersion", 0))
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("order.invalid-transition"));
        }
    }

    @Test
    void kitchenCanAcceptAnAlreadyPaidOrderAndTheLegacyRefundCommandCannotConfirmIt() throws Exception {
        UUID checkoutId = startCheckout();
        long orderId = payments.confirm(capture(payments.prepare(checkoutId), NOW)).orderId();
        long kitchen = seedUser(UserRole.EMPLOYEE);
        send("/orders/" + orderId + "/actions", bearer(kitchen),
                Map.of("action", "ACCEPT", "requestId", UUID.randomUUID(), "expectedVersion", 0))
                .andExpect(status().isOk()).andExpect(jsonPath("$.stateOrder").value("IN_KITCHEN"))
                .andExpect(jsonPath("$.paymentStatus").value("CAPTURED"));

        String admin = bearer(seedUser(UserRole.ADMIN));
        send("/orders/" + orderId + "/actions", admin, Map.of(
                "action", "CANCEL", "requestId", UUID.randomUUID(), "expectedVersion", 1, "reason", "Cierre de prueba"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.paymentStatus").value("REFUND_PENDING"));
        read(customer, checkoutId).andExpect(jsonPath("$.refundStatus").value("REFUND_PENDING"));
        send("/orders/" + orderId + "/actions", admin,
                Map.of("action", "CONFIRM_REFUND", "requestId", UUID.randomUUID(), "expectedVersion", 2))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("order.invalid-transition"));
    }

    @Test
    void v1KitchenReplaysAcrossRoutesAndPublishesVerifiedTransitionsOnce() throws Exception {
        var fixture = orderAwaitingAcceptance();
        String path = "/api/v1/orders/" + fixture.orderId() + "/actions";
        var accept = acceptCommand();
        var accepted = body(send(path, fixture.kitchen(), accept).andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("IN_KITCHEN"))
                .andExpect(jsonPath("$.availableActions[0]").value("MARK_READY")));
        assertThat(body(send(path, fixture.kitchen(), accept).andExpect(status().isOk()))).isEqualTo(accepted);
        accept(fixture, accept).andExpect(status().isOk()).andExpect(jsonPath("$.version").value(1));
        var ready = Map.of("action", "MARK_READY", "requestId", UUID.randomUUID(), "expectedVersion", 1);
        send(path, fixture.kitchen(), Map.of(
                "action", "MARK_READY", "requestId", accept.get("requestId"), "expectedVersion", 1))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("order.request-id-reused"));
        send(path, fixture.kitchen(), Map.of(
                "action", "MARK_READY", "requestId", ready.get("requestId"), "expectedVersion", 0))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("order.stale-version"));
        send(path, fixture.kitchen(), ready).andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("READY")).andExpect(jsonPath("$.availableActions").isEmpty());
        send(path, fixture.kitchen(), ready).andExpect(status().isOk()).andExpect(jsonPath("$.version").value(2));

        var events = orderEvents(fixture.orderId());
        assertThat(events).extracting(OrderEvent::eventSequence).containsExactly(1L, 2L, 3L);
        assertThat(events).extracting(event -> event.payload().path("state").asString())
                .containsExactly("PENDING", "IN_KITCHEN", "READY");
        assertThat(events.getLast().correlationId()).isEqualTo(ready.get("requestId"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"REJECT", "CANCEL"})
    void v1ClosingActionsPreserveVerifiedRefundAndPublishOnlyOnce(String action) throws Exception {
        var fixture = orderAwaitingAcceptance();
        String path = "/api/v1/orders/" + fixture.orderId() + "/actions";
        boolean cancel = action.equals("CANCEL");
        String token = cancel ? customer : fixture.kitchen();
        var missingReason = Map.of("action", action, "requestId", UUID.randomUUID(), "expectedVersion", 0);
        send(path, token, missingReason).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("order.invalid-reason"));
        UUID requestId = UUID.randomUUID();
        var command = Map.of("action", action, "requestId", requestId, "expectedVersion", 0, "reason", "No se puede servir");
        var closed = body(send(path, token, command).andExpect(status().isOk())
                .andExpect(jsonPath("$.view").value(cancel ? "CLIENT" : "KITCHEN"))
                .andExpect(jsonPath("$.state").value("CANCELLED"))
                .andExpect(jsonPath("$.availableActions").isEmpty())
                .andExpect(jsonPath("$.deliveryAddress").doesNotHaveJsonPath()));
        assertThat(closed.has("refundStatus")).isEqualTo(cancel);
        if (cancel) {
            assertThat(closed.path("refundStatus").asString()).isEqualTo("REFUND_PENDING");
            assertThat(closed.at("/totals/totalMinor").asLong()).isEqualTo(2430);
        }
        assertThat(body(send(path, token, command).andExpect(status().isOk()))).isEqualTo(closed);
        read(customer, fixture.checkoutId()).andExpect(jsonPath("$.refundStatus").value("REFUND_PENDING"));
        assertStateEvent(fixture, "CANCELLED", requestId);
    }

    @Test
    void lateAcceptCommitsTheSystemClosureBeforeReturningConflictAndDoesNotRepeatIt() throws Exception {
        var fixture = orderAwaitingAcceptance();
        var command = acceptCommand();
        when(checkoutTime.instant()).thenReturn(ACCEPT_BY);

        send("/api/v1/orders/" + fixture.orderId() + "/actions", fixture.kitchen(), command)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("order.acceptance-expired"));
        accept(fixture, command).andExpect(status().isConflict());
        assertThat(orders.expireDueOrders()).isZero();
        assertExpired(fixture);
    }

    @Test
    void workerSkipsAnOrderLockedByAcceptanceAndTheAcceptRetryDoesNotPublishTwice() throws Exception {
        var fixture = orderAwaitingAcceptance();
        var command = acceptCommand();
        var accepted = new CountDownLatch(1);
        var release = new CountDownLatch(1);

        try (var pool = Executors.newSingleThreadExecutor()) {
            var winner = pool.submit(() -> transactions.executeWithoutResult(transaction -> {
                assertDoesNotThrow(() -> accept(fixture, command).andExpect(status().isOk()));
                accepted.countDown();
                awaitSignal(release);
            }));
            try {
                awaitSignal(accepted);
                when(checkoutTime.instant()).thenReturn(ACCEPT_BY);
                assertThat(orders.expireDueOrders()).isZero();
            } finally {
                release.countDown();
            }
            winner.get(15, TimeUnit.SECONDS);
        }

        accept(fixture, command).andExpect(status().isOk()).andExpect(jsonPath("$.stateOrder").value("IN_KITCHEN"));
        assertThat(orders.expireDueOrders()).isZero();
        read(customer, fixture.checkoutId()).andExpect(jsonPath("$.refundStatus").value("NONE"));
        assertStateEvent(fixture, "IN_KITCHEN", (UUID) command.get("requestId"));
    }

    @Test
    void workerWinningTheRowLockMakesConcurrentAcceptanceStale() throws Exception {
        var fixture = orderAwaitingAcceptance();
        var command = acceptCommand();
        var expired = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var accepting = new CountDownLatch(1);
        when(checkoutTime.instant()).thenReturn(ACCEPT_BY);

        try (var pool = Executors.newFixedThreadPool(2)) {
            var winner = pool.submit(() -> transactions.executeWithoutResult(transaction -> {
                assertThat(orders.expireDueOrders()).isOne();
                expired.countDown();
                awaitSignal(release);
            }));
            try {
                awaitSignal(expired);
                var loser = pool.submit(() -> {
                    accepting.countDown();
                    accept(fixture, command).andExpect(status().isConflict())
                            .andExpect(jsonPath("$.code").value("order.stale-version"));
                    return null;
                });
                awaitSignal(accepting);
                release.countDown();
                loser.get(15, TimeUnit.SECONDS);
            } finally {
                release.countDown();
            }
            winner.get(15, TimeUnit.SECONDS);
        }
        assertExpired(fixture);
    }

    @Test
    void aRestartedOptInWorkerRecoversAnOverdueOrderAfterRollback() throws Exception {
        var fixture = orderAwaitingAcceptance();
        assertThat(application.getBeansOfType(OrderDeadlineWorker.class)).isEmpty();
        assertThat(orders.expireDueOrders()).isZero();
        when(checkoutTime.instant()).thenReturn(ACCEPT_BY);

        transactions.executeWithoutResult(transaction -> {
            assertThat(orders.expireDueOrders()).isOne();
            transaction.setRollbackOnly();
        });
        assertThat(orderEvents(fixture.orderId())).hasSize(1);
        read(customer, fixture.checkoutId()).andExpect(jsonPath("$.refundStatus").value("NONE"));

        try (var worker = new AnnotationConfigApplicationContext()) {
            worker.setParent(application);
            worker.getEnvironment().setActiveProfiles("postgres", "order-deadlines");
            worker.register(OrderDeadlineWorker.class);
            worker.refresh();
            await().atMost(Duration.ofSeconds(10)).until(() -> orderEvents(fixture.orderId()).size() == 2);
        }
        assertExpired(fixture);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "EVT01_KAFKA_HOME", matches = ".+")
    void expiryPersistsWithoutKafkaAndTheRelayPublishesItAfterCreationWhenTheBrokerStarts(@TempDir Path temp)
            throws Exception {
        var fixture = orderAwaitingAcceptance();
        when(checkoutTime.instant()).thenReturn(ACCEPT_BY);
        assertThat(orders.expireDueOrders()).isOne();
        var expected = orderEvents(fixture.orderId());
        assertExpired(fixture);
        int pending = jdbc.sql("SELECT count(*) FROM order_event_outbox WHERE published_at IS NULL")
                .query(Integer.class).single();

        try (var broker = new LocalKafka(temp)) {
            broker.start();
            broker.createTopic();
            var producer = broker.producerFactory();
            var metrics = new SimpleMeterRegistry();
            try {
                var relay = new OrderEventRelay(outbox, new KafkaTemplate<>(producer), transactionManager, metrics);
                for (int published = 0; published < pending; published++) {
                    assertThat(relay.publishNext()).isTrue();
                }
                assertThat(relay.publishNext()).isFalse();
                assertThat(broker.readRecords(pending).stream()
                        .filter(record -> record.key().equals(Long.toString(fixture.orderId())))
                        .map(record -> eventJson.read(record.value())).toList()).containsExactlyElementsOf(expected);
            } finally {
                metrics.close();
                producer.destroy();
            }
        }
    }

    @Test
    void rejectsWrongCorrelationAmountCurrencyAndSecondCaptureForTheSameAttempt() throws Exception {
        UUID checkoutId = startCheckout();
        PaymentTarget target = payments.prepare(checkoutId);
        String charge = "sandbox:charge-" + UUID.randomUUID();
        var evidence = new VerifiedCapture(checkoutId, target.paymentReference(), charge, 2430, "EUR", NOW);
        assertCaptureRejected(new VerifiedCapture(checkoutId, UUID.randomUUID(), charge, 2430, "EUR", NOW),
                "checkout.payment-mismatch");
        assertCaptureRejected(new VerifiedCapture(checkoutId, target.paymentReference(), charge, 2429, "EUR", NOW),
                "checkout.amount-mismatch");
        assertCaptureRejected(new VerifiedCapture(checkoutId, target.paymentReference(), charge, 2430, "USD", NOW),
                "checkout.amount-mismatch");
        assertCaptureRejected(new VerifiedCapture(checkoutId, target.paymentReference(), charge, 2430, "EUR",
                NOW.minusSeconds(1)), "checkout.capture-invalid");
        assertThat(orderCount(checkoutId)).isZero();
        assertThat(eventCount(checkoutId)).isZero();
        assertCart(revision, 2);
        payments.confirm(evidence);
        assertCaptureRejected(capture(target, NOW), "checkout.capture-conflict");
        assertThat(orderCount(checkoutId)).isOne();
    }

    @Test
    void serializesConcurrentCaptureReplaysAndKeepsTheNewCartRevision() throws Exception {
        UUID checkoutId = startCheckout();
        var evidence = capture(payments.prepare(checkoutId), NOW);
        UUID newer = editCart();
        var barrier = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                return payments.confirm(evidence);
            });
            var second = pool.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                return payments.confirm(evidence);
            });
            assertThat(first.get(15, TimeUnit.SECONDS)).isEqualTo(second.get(15, TimeUnit.SECONDS));
        }
        assertThat(orderCount(checkoutId)).isOne();
        assertThat(eventCount(checkoutId)).isOne();
        assertCart(newer, 3);
    }

    @Test
    void rollsBackCaptureCheckoutOrderAndOutboxTogetherAndCanRetry() throws Exception {
        UUID checkoutId = startCheckout();
        var evidence = capture(payments.prepare(checkoutId), NOW);
        transactions.executeWithoutResult(transaction -> {
            var result = payments.confirm(evidence);
            assertThat(result.orderId()).isNotNull();
            assertThat(eventCount(checkoutId)).isOne();
            transaction.setRollbackOnly();
        });
        assertThat(orderCount(checkoutId)).isZero();
        assertThat(eventCount(checkoutId)).isZero();
        assertCart(revision, 2);
        read(customer, checkoutId).andExpect(jsonPath("$.status").value("PENDING_PAYMENT"));
        assertThat(payments.confirm(evidence).orderId()).isNotNull();
        assertThat(orderCount(checkoutId)).isOne();
        assertThat(eventCount(checkoutId)).isOne();
    }

    @Test
    void oneProviderChargeCannotPayDifferentAttemptsEvenWithMatchingSnapshots() throws Exception {
        UUID firstId = startCheckout();
        VerifiedCapture evidence = capture(payments.prepare(firstId), NOW);
        payments.confirm(evidence);

        revision = editCart();
        revision = editCart();
        UUID secondId = startCheckout();
        PaymentTarget secondTarget = payments.prepare(secondId);
        var duplicate = new VerifiedCapture(secondId, secondTarget.paymentReference(), evidence.chargeReference(),
                evidence.amountMinor(), evidence.currency(), evidence.capturedAt());
        assertThatThrownBy(() -> payments.confirm(duplicate)).hasStackTraceContaining("checkout_unique_charge");
        assertThat(orderCount(firstId)).isOne();
        assertThat(orderCount(secondId)).isZero();
        assertThat(eventCount(secondId)).isZero();
        assertCart(revision, 2);
    }

    @Test
    void serializesTwoStartsForTheSameRevisionWithDifferentKeysAndConstrainsTheDatabase() throws Exception {
        UUID firstQuote = createQuote();
        UUID secondQuote = createQuote();
        UUID firstKey = UUID.randomUUID();
        UUID secondKey = UUID.randomUUID();
        var barrier = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                return start(customer, firstQuote, revision, firstKey).andReturn().getResponse().getStatus();
            });
            var second = pool.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                return start(customer, secondQuote, revision, secondKey).andReturn().getResponse().getStatus();
            });
            int firstStatus = first.get(15, TimeUnit.SECONDS);
            assertThat(new int[] {firstStatus, second.get(15, TimeUnit.SECONDS)}).containsExactlyInAnyOrder(201, 409);
            start(customer, firstStatus == 201 ? firstQuote : secondQuote, revision,
                    firstStatus == 201 ? firstKey : secondKey).andExpect(status().isOk());
        }
        assertThatThrownBy(() -> jdbc.sql("""
                INSERT INTO checkout_attempt
                (id, client_id, quote_id, cart_revision, idempotency_key, fingerprint, pay_by, status, refund_status)
                SELECT gen_random_uuid(), client_id, quote_id, cart_revision, gen_random_uuid(), fingerprint, pay_by,
                       status, refund_status FROM checkout_attempt WHERE client_id = :client
                """).param("client", clientId).update()).isInstanceOf(DuplicateKeyException.class)
                .hasMessageContaining("checkout_one_chargeable_revision");
    }

    private void changed(UUID quoteId) throws Exception {
        start(customer, quoteId, revision, UUID.randomUUID()).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("quote.changed"));
    }

    private UUID startCheckout() throws Exception {
        return id(body(start(customer, createQuote(), revision, UUID.randomUUID())
                .andExpect(status().isCreated())), "checkoutId");
    }

    private AwaitingAcceptance orderAwaitingAcceptance() throws Exception {
        UUID checkoutId = startCheckout();
        long orderId = payments.confirm(capture(payments.prepare(checkoutId), NOW)).orderId();
        jdbc.sql("UPDATE orders SET accept_by = :deadline WHERE id = :id")
                .param("id", orderId).param("deadline", ACCEPT_BY.atOffset(ZoneOffset.UTC)).update();
        return new AwaitingAcceptance(checkoutId, orderId, bearer(seedUser(UserRole.EMPLOYEE)));
    }

    private record AwaitingAcceptance(UUID checkoutId, long orderId, String kitchen) {}

    private Map<String, Object> acceptCommand() {
        return Map.of("action", "ACCEPT", "requestId", UUID.randomUUID(), "expectedVersion", 0);
    }

    private ResultActions accept(AwaitingAcceptance fixture, Map<String, Object> command) throws Exception {
        return send("/orders/" + fixture.orderId() + "/actions", fixture.kitchen(), command);
    }

    private void assertExpired(AwaitingAcceptance fixture) throws Exception {
        read(customer, fixture.checkoutId()).andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.refundStatus").value("REFUND_PENDING"))
                .andExpect(jsonPath("$.orderId").value(Long.toString(fixture.orderId())));
        mvc.perform(get("/orders/{id}", fixture.orderId()).header(AUTHORIZATION, customer))
                .andExpect(jsonPath("$.stateOrder").value("CANCELLED"))
                .andExpect(jsonPath("$.paymentStatus").value("REFUND_PENDING"))
                .andExpect(jsonPath("$.history.length()").value(2));
        assertThat(jdbc.sql("""
                SELECT action, actor_id, reason FROM order_event WHERE order_id = :id ORDER BY id DESC LIMIT 1
                """).param("id", fixture.orderId()).query().singleRow())
                .containsEntry("action", "CANCEL").containsEntry("actor_id", null)
                .containsEntry("reason", "Venció el plazo de aceptación de cocina.");
        assertStateEvent(fixture, "CANCELLED", fixture.checkoutId());
    }

    private List<OrderEvent> orderEvents(long orderId) {
        return jdbc.sql("SELECT envelope::text FROM order_event_outbox WHERE aggregate_id = :id ORDER BY event_sequence")
                .param("id", Long.toString(orderId)).query(String.class).list().stream().map(eventJson::read).toList();
    }

    private void assertStateEvent(AwaitingAcceptance fixture, String state, UUID correlationId) {
        var events = orderEvents(fixture.orderId());
        assertThat(events).hasSize(2).extracting(OrderEvent::eventSequence).containsExactly(1L, 2L);
        var transition = events.getLast();
        assertThat(transition.eventType()).isEqualTo("order.state-changed");
        assertThat(transition.aggregateVersion()).isOne();
        assertThat(transition.correlationId()).isEqualTo(correlationId);
        assertThat(transition.payload()).isEqualTo(json.createObjectNode().put("state", state));
    }

    private static void awaitSignal(CountDownLatch latch) {
        assertDoesNotThrow(() -> assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue());
    }

    private static VerifiedCapture capture(PaymentTarget target, Instant capturedAt) {
        return new VerifiedCapture(target.checkoutId(), target.paymentReference(), "sandbox:charge-" + UUID.randomUUID(),
                target.amountMinor(), target.currency(), capturedAt);
    }

    private void assertCaptureRejected(VerifiedCapture capture, String code) {
        assertThatThrownBy(() -> payments.confirm(capture)).isInstanceOfSatisfying(OrderWorkflowException.class,
                error -> assertThat(error.getCode()).isEqualTo(code));
    }

    private long orderCount(UUID checkoutId) {
        return jdbc.sql("SELECT count(*) FROM orders WHERE checkout_id = :id")
                .param("id", checkoutId).query(Long.class).single();
    }

    private long eventCount(UUID checkoutId) {
        return jdbc.sql("SELECT count(*) FROM order_event_outbox WHERE envelope->>'correlationId' = :id")
                .param("id", checkoutId.toString()).query(Long.class).single();
    }

    private void assertCart(UUID expectedRevision, int quantity) throws Exception {
        mvc.perform(get("/cart").header(AUTHORIZATION, customer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.revision").value(expectedRevision.toString()))
                .andExpect(jsonPath("$.items[0].quantity").value(quantity));
    }

    private ResultActions quote() throws Exception {
        return send(QUOTES, customer, Map.of("cartRevision", revision, "addressId", addressId));
    }

    private UUID createQuote() throws Exception {
        return id(body(quote().andExpect(status().isCreated())), "quoteId");
    }

    private ResultActions send(String path, String token, Object payload) throws Exception {
        return mvc.perform(post(path).header(AUTHORIZATION, token).contentType(APPLICATION_JSON)
                .content(json.writeValueAsBytes(payload)));
    }

    private ResultActions start(String token, UUID quoteId, UUID revision, UUID key) throws Exception {
        return mvc.perform(post(CHECKOUTS).header(AUTHORIZATION, token).header("Idempotency-Key", key)
                .contentType(APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("quoteId", quoteId, "cartRevision", revision))));
    }

    private ResultActions read(String token, UUID checkoutId) throws Exception {
        return mvc.perform(get(CHECKOUTS + "/{id}", checkoutId).header(AUTHORIZATION, token));
    }

    private JsonNode body(ResultActions response) throws Exception {
        return json.readTree(response.andReturn().getResponse().getContentAsByteArray());
    }

    private UUID id(JsonNode node, String field) {
        return UUID.fromString(node.get(field).asText());
    }

    private UUID editCart() throws Exception {
        return id(body(send("/cart/items", customer, Map.of("restaurantId", restaurantId, "productId", productId))
                .andExpect(status().isOk())), "revision");
    }

    private void productChange(String assignment) {
        jdbc.sql("UPDATE product SET " + assignment + " WHERE id = :id").param("id", productId).update();
    }

    private void zone(int priority) {
        jdbc.sql("""
                INSERT INTO delivery_zone (restaurant_id, priority, area, fee, minimum_subtotal, lead_minutes)
                VALUES (:restaurant, :priority, public.ST_Multi(public.ST_GeomFromText(:area, 4326)), 2.50, 0, 40)
                """).param("restaurant", restaurantId).param("priority", priority).param("area", ZONE).update();
    }

    private void setAddress(String street, VerifiedPoint point) {
        when(addresses.resolve(addressId, clientId)).thenReturn(Optional.of(
                new VerifiedAddress(addressId, street, "Localidad de prueba", "41000", null, point)));
    }

    private long seedUser(UserRole role) {
        long userId = jdbc.sql("INSERT INTO usuario (username, active) VALUES (:name, true) RETURNING id")
                .param("name", UUID.randomUUID().toString()).query(Long.class).single();
        switch (role) {
            case CLIENT -> jdbc.sql("INSERT INTO client (id) VALUES (:id)").param("id", userId).update();
            case ADMIN -> jdbc.sql("INSERT INTO admin (id) VALUES (:id)").param("id", userId).update();
            case EMPLOYEE -> {
                jdbc.sql("INSERT INTO employee (id, is_boss, restaurant_id) VALUES (:id, false, :restaurant)")
                        .param("id", userId).param("restaurant", restaurantId).update();
                jdbc.sql("""
                        INSERT INTO restaurant_membership (id, user_id, restaurant_id, role)
                        VALUES (gen_random_uuid(), :id, :restaurant, 'KITCHEN')
                        """).param("id", userId).param("restaurant", restaurantId).update();
            }
            default -> throw new IllegalArgumentException("Role not used by checkout fixtures");
        }
        jdbc.sql("INSERT INTO user_roles VALUES (:id, :role)").param("id", userId).param("role", role.ordinal()).update();
        return userId;
    }

    private String bearer(long id) {
        return "Bearer " + jwt.generateToken(users.findById(id).orElseThrow());
    }
}
