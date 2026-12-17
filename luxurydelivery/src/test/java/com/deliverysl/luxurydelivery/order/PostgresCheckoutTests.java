package com.deliverysl.luxurydelivery.order;

import com.deliverysl.luxurydelivery.coverage.service.VerifiedDeliveryCoverage.VerifiedPoint;
import com.deliverysl.luxurydelivery.geo.service.VerifiedAddressResolver;
import com.deliverysl.luxurydelivery.geo.service.VerifiedAddressResolver.VerifiedAddress;
import com.deliverysl.luxurydelivery.security.jwt.access.JwtProvider;
import com.deliverysl.luxurydelivery.user.model.UserRole;
import com.deliverysl.luxurydelivery.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.time.InstantSource;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.nullValue;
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
    private static final String QUOTES = "/api/v1/quotes";
    private static final String CHECKOUTS = "/api/v1/checkouts";
    private static final String ZONE = "POLYGON((0 0,4 0,4 4,0 4,0 0))";

    @Autowired private JdbcClient jdbc;
    @Autowired private JwtProvider jwt;
    @Autowired private UserRepository users;
    @Autowired private MockMvc mvc;
    @Autowired private JsonMapper json;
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

    @Test
    void readsARefundWithoutAnOperationalOrder() throws Exception {
        UUID checkoutId = id(body(start(customer, createQuote(), revision, UUID.randomUUID())
                .andExpect(status().isCreated())), "checkoutId");
        // Fixture for the state ORD-02/PAY will write only after verifying a capture.
        jdbc.sql("""
                UPDATE checkout_attempt SET status = 'CLOSED_UNFULFILLED', refund_status = 'REFUND_PENDING'
                WHERE id = :id
                """).param("id", checkoutId).update();
        when(checkoutTime.instant()).thenReturn(NOW.plusSeconds(601));
        read(customer, checkoutId).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CLOSED_UNFULFILLED"))
                .andExpect(jsonPath("$.paymentStatus").value("CAPTURED"))
                .andExpect(jsonPath("$.refundStatus").value("REFUND_PENDING"))
                .andExpect(jsonPath("$.orderId").value(nullValue()));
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
        String table = role == UserRole.CLIENT ? "client" : "admin";
        jdbc.sql("INSERT INTO " + table + " (id) VALUES (:id)").param("id", userId).update();
        jdbc.sql("INSERT INTO user_roles VALUES (:id, :role)").param("id", userId).param("role", role.ordinal()).update();
        return userId;
    }

    private String bearer(long id) {
        return "Bearer " + jwt.generateToken(users.findById(id).orElseThrow());
    }
}
