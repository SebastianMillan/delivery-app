package com.deliverysl.luxurydelivery.dispatch;

import com.deliverysl.luxurydelivery.LuxurydeliveryApplication;
import com.deliverysl.luxurydelivery.events.LocalKafka;
import com.deliverysl.luxurydelivery.events.OrderEvent;
import com.deliverysl.luxurydelivery.events.OrderEventJson;
import com.deliverysl.luxurydelivery.events.OrderEventOutbox;
import com.deliverysl.luxurydelivery.events.OrderEventRelay;
import com.deliverysl.luxurydelivery.security.jwt.access.JwtProvider;
import com.deliverysl.luxurydelivery.user.model.UserRole;
import com.deliverysl.luxurydelivery.user.repository.UserRepository;
import com.deliverysl.luxurydelivery.utils.DefaultsIds;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.awaitility.Awaitility.await;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.http.HttpHeaders.CACHE_CONTROL;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@EnabledIfSystemProperty(named = "dsp01.postgres.tests", matches = "true")
@ActiveProfiles({"postgres", "dispatch"})
@SpringBootTest(properties = {
        "jwt.secret=local-test-signing-key-not-for-runtime",
        "app.dispatch.expiry-delay-ms=3600000"
})
@AutoConfigureMockMvc
class PostgresDispatchTests {
    private static final String AVAILABILITY = "/api/v1/rider/availability";
    private static final String ELIGIBLE_RIDERS = "/api/v1/dispatch/restaurants/{restaurantId}/eligible-riders";
    private static final String MINE = "/api/v1/rider/offers";
    private static final String ORDERS = "/api/v1/orders/{orderId}/offers";
    private static final String ACTION = MINE + "/{offerId}/actions";

    @Autowired private JdbcClient jdbc;
    @Autowired private Environment env;
    @Autowired private MockMvc mvc;
    @Autowired private JwtProvider jwt;
    @Autowired private UserRepository users;
    @Autowired private JsonMapper json;
    @Autowired private PlatformTransactionManager transactions;
    @Autowired private OrderEventJson eventJson;
    @Autowired private OrderEventOutbox outbox;

    private long site;
    private long otherSite;
    private long firstRider;
    private long secondRider;
    private long order;
    private String dispatcher;
    private String otherDispatcher;

    @BeforeEach
    void fixture() {
        site = site();
        otherSite = site();
        dispatcher = token(dispatcher(site));
        otherDispatcher = token(dispatcher(otherSite));
        firstRider = rider(true);
        secondRider = rider(true);
        order = order();
    }

    @Test
    void eligibleRidersConcealSitesWithoutDispatchWrite() throws Exception {
        mvc.perform(get(ELIGIBLE_RIDERS, site)).andExpect(status().isUnauthorized());
        long reader = dispatcher(site);
        jdbc.sql("UPDATE restaurant_membership SET role = 'RESTAURANT_ADMIN' WHERE user_id = :id")
                .param("id", reader).update();
        long technicalDispatcher = dispatcher(DefaultsIds.DEFAULT_RESTAURANT_ID);

        assertEligibleRidersNotFound(site, otherDispatcher);
        assertEligibleRidersNotFound(site, token(reader));
        assertEligibleRidersNotFound(site, token(firstRider));
        assertEligibleRidersNotFound(Long.MAX_VALUE, dispatcher);
        assertEligibleRidersNotFound(DefaultsIds.DEFAULT_RESTAURANT_ID, token(technicalDispatcher));
        assertEligiblePage(
                mvc.perform(get(ELIGIBLE_RIDERS, site).header(AUTHORIZATION, dispatcher)),
                0, 20, false, List.of());
        jdbc.sql("UPDATE restaurant SET active = false WHERE id = :id").param("id", site).update();
        assertEligibleRidersNotFound(site, dispatcher);
    }

    @Test
    void eligibleRidersApplyShiftAndEffectiveGlobalPermissionBeforeStablePagination() throws Exception {
        setAvailability(firstRider, site, true).andExpect(status().isOk());
        setAvailability(secondRider, otherSite, true).andExpect(status().isOk());
        long offlineRider = rider(true);
        setAvailability(offlineRider, site, false).andExpect(status().isOk());
        long revokedRider = rider(true);
        setAvailability(revokedRider, site, true).andExpect(status().isOk());
        jdbc.sql("DELETE FROM global_role_grant WHERE user_id = :rider").param("rider", revokedRider).update();

        for (String flag : List.of("active", "account_non_locked", "account_non_expired", "credentials_non_expired")) {
            long unavailable = rider(true);
            setAvailability(unavailable, site, true).andExpect(status().isOk());
            jdbc.sql("UPDATE usuario SET " + flag + " = false WHERE id = :id").param("id", unavailable).update();
        }
        long lastRider = rider(true);
        setAvailability(lastRider, site, true).andExpect(status().isOk());

        assertEligiblePage(eligiblePage(0, 1), 0, 1, true, List.of(firstRider));
        assertEligiblePage(eligiblePage(1, 1), 1, 1, false, List.of(lastRider));
        assertEligiblePage(eligiblePage(0, 1), 0, 1, true, List.of(firstRider));
        assertEligiblePage(eligiblePage(Integer.MAX_VALUE, 100), Integer.MAX_VALUE, 100, false, List.of());
        eligiblePage(-1, 1).andExpect(status().isBadRequest());
        eligiblePage(0, 0).andExpect(status().isBadRequest());
        eligiblePage(0, 101).andExpect(status().isBadRequest());
        mvc.perform(get(ELIGIBLE_RIDERS, "not-an-id").header(AUTHORIZATION, dispatcher))
                .andExpect(status().isBadRequest());
    }

    @Test
    void eligibleRidersExcludeBusyRidersAndIssuingAnOfferRevalidatesTheSelection() throws Exception {
        setAvailability(firstRider, site, true).andExpect(status().isOk());
        setAvailability(secondRider, site, true).andExpect(status().isOk());
        long reservationOrder = order();
        UUID offer = issue(reservationOrder, firstRider);
        assertEligiblePage(eligiblePage(0, 20), 0, 20, false, List.of(firstRider, secondRider));

        respond(mvc, firstRider, offer, action("ACCEPT")).andExpect(status().isOk());
        // Isolate the durable reservation from the legacy order rider pointer.
        jdbc.sql("UPDATE orders SET rider_id = NULL WHERE id = :id").param("id", reservationOrder).update();
        long legacyOrder = order();
        jdbc.sql("""
                UPDATE orders SET restaurant_id = :otherSite, rider_id = :rider, state_order = 'ON_DELIVERY'
                WHERE id = :id
                """).param("otherSite", otherSite).param("rider", secondRider).param("id", legacyOrder).update();

        assertEligiblePage(eligiblePage(0, 20), 0, 20, false, List.of());
        for (long rider : List.of(firstRider, secondRider)) {
            issue(dispatcher, order, issueBody(rider, 1, UUID.randomUUID()))
                    .andExpect(status().isUnprocessableContent())
                    .andExpect(jsonPath("$.code").value("dispatch.rider-unavailable"));
        }

        jdbc.sql("UPDATE dispatch_offer SET released_at = statement_timestamp() WHERE id = :id").param("id", offer).update();
        jdbc.sql("UPDATE orders SET state_order = 'DELIVERED' WHERE id = :id").param("id", legacyOrder).update();
        assertEligiblePage(eligiblePage(0, 20), 0, 20, false, List.of(firstRider, secondRider));
    }

    @Test
    void usesEffectivePermissionsAndReturnsOnlyOwnOffersWithoutDestination() throws Exception {
        mvc.perform(get(MINE)).andExpect(status().isUnauthorized());
        mvc.perform(get(MINE).header(AUTHORIZATION, token(rider(false)))).andExpect(status().isForbidden());
        mvc.perform(get(ORDERS, order).header(AUTHORIZATION, otherDispatcher)).andExpect(status().isNotFound());
        issue(otherDispatcher, order, issueBody(firstRider, 1, UUID.randomUUID())).andExpect(status().isNotFound());
        setAvailability(firstRider, null, true).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("dispatch.site-required"));
        setAvailability(firstRider, otherSite, true).andExpect(status().isOk());
        issue(dispatcher, order, issueBody(firstRider, 1, UUID.randomUUID())).andExpect(status().isUnprocessableContent());
        mvc.perform(put(AVAILABILITY).param("restaurantId", String.valueOf(site)).header(AUTHORIZATION, token(firstRider))
                        .contentType(APPLICATION_JSON).content("{\"available\":true,\"latitude\":1}"))
                .andExpect(status().isBadRequest());
        setAvailability(firstRider, site, true).andExpect(status().isOk());
        setAvailability(firstRider, null, true).andExpect(status().isOk());
        setAvailability(secondRider, site, true).andExpect(status().isOk());

        UUID requestId = UUID.randomUUID();
        issue(dispatcher, order, issueBody(firstRider, 0, UUID.randomUUID())).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("dispatch.stale-version"));
        UUID firstOffer = offerId(issue(dispatcher, order, issueBody(firstRider, 1, requestId)).andExpect(status().isCreated()));
        assertThat(jdbc.sql("""
                SELECT expires_at - statement_timestamp() BETWEEN interval '110 seconds' AND interval '120 seconds'
                FROM dispatch_offer WHERE id = :id
                """).param("id", firstOffer).query(Boolean.class).single()).isTrue();
        assertThat(offerId(issue(dispatcher, order, issueBody(firstRider, 1, requestId)).andExpect(status().isOk())))
                .isEqualTo(firstOffer);
        issue(dispatcher, order, issueBody(secondRider, 1, requestId)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("dispatch.request-id-reused"));
        issue(dispatcher, order, issueBody(firstRider, 1, UUID.randomUUID())).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("dispatch.offer-pending"));
        UUID secondOffer = issue(order, secondRider);

        var response = mvc.perform(get(MINE).header(AUTHORIZATION, token(firstRider)))
                .andExpect(status().isOk()).andExpect(header().string(CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].offerId").value(firstOffer.toString()))
                .andReturn().getResponse();
        assertThat(json.readTree(response.getContentAsByteArray()).get("items").get(0).propertyNames())
                .containsExactlyInAnyOrder("offerId", "orderId", "riderId", "restaurantId", "status", "expiresAt", "version");
        mvc.perform(get(ORDERS, order).param("size", "1").header(AUTHORIZATION, dispatcher))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.hasNext").value(true));

        var decline = action("DECLINE");
        respond(mvc, firstRider, secondOffer, decline).andExpect(status().isNotFound());
        respond(mvc, firstRider, firstOffer, Map.of("action", "ACCEPT", "requestId", UUID.randomUUID(), "expectedVersion", 1))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("dispatch.stale-version"));
        respond(mvc, firstRider, firstOffer, decline).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DECLINED")).andExpect(jsonPath("$.version").value(1));
        respond(mvc, firstRider, firstOffer, decline).andExpect(status().isOk());
        assertThat(assignmentEvents(order)).isEmpty();
        jdbc.sql("DELETE FROM global_role_grant WHERE user_id = :rider").param("rider", secondRider).update();
        mvc.perform(get(MINE).header(AUTHORIZATION, token(secondRider))).andExpect(status().isForbidden());
        respond(mvc, secondRider, secondOffer, action("ACCEPT")).andExpect(status().isForbidden());
    }

    @Test
    void changingShiftInvalidatesOffersAndAnExistingLegacyAssignmentConsumesCapacity() throws Exception {
        setAvailability(firstRider, site, true).andExpect(status().isOk());
        UUID offer = issue(order, firstRider);
        setAvailability(firstRider, otherSite, true).andExpect(status().isOk());
        setAvailability(firstRider, site, true).andExpect(status().isOk());
        respond(mvc, firstRider, offer, action("ACCEPT")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("dispatch.offer-closed"));
        assertThat(storedStatus(offer)).isEqualTo("INVALIDATED");
        long assigned = order();
        jdbc.sql("UPDATE orders SET rider_id = :rider, state_order = 'ON_DELIVERY' WHERE id = :id")
                .param("id", assigned).param("rider", firstRider).update();
        issue(dispatcher, order, issueBody(firstRider, 1, UUID.randomUUID())).andExpect(status().isUnprocessableContent());
        assertThat(assignmentEvents(order)).isEmpty();
    }

    @Test
    void concurrentRidersCommitOneAssignmentAgainstTheCurrentReadyVersion() throws Exception {
        setAvailability(firstRider, site, true).andExpect(status().isOk());
        setAvailability(secondRider, site, true).andExpect(status().isOk());
        UUID first = issue(order, firstRider);
        UUID second = issue(order, secondRider);
        jdbc.sql("UPDATE orders SET state_order = 'READY', version = 2 WHERE id = :id").param("id", order).update();
        var firstAction = action("ACCEPT");
        var secondAction = action("ACCEPT");

        assertThat(race("SELECT id FROM orders WHERE id = :id FOR UPDATE", order, "%FOR NO KEY UPDATE OF o FOR SHARE OF r%",
                () -> statusCode(firstRider, first, firstAction), () -> statusCode(secondRider, second, secondAction)))
                .containsExactlyInAnyOrder(200, 409);

        assertThat(List.of(storedStatus(first), storedStatus(second))).containsExactlyInAnyOrder("ACCEPTED", "INVALIDATED");
        boolean firstWon = storedStatus(first).equals("ACCEPTED");
        long winner = firstWon ? firstRider : secondRider;
        long loser = firstWon ? secondRider : firstRider;
        UUID winningOffer = firstWon ? first : second;
        var winningAction = firstWon ? firstAction : secondAction;
        var accepted = respond(mvc, winner, winningOffer, winningAction).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACCEPTED"))
                .andExpect(jsonPath("$.deliveryAddress").doesNotHaveJsonPath()).andReturn().getResponse();
        String assignmentId = json.readTree(accepted.getContentAsByteArray()).get("assignmentId").stringValue();
        assertThat(jdbc.sql("SELECT version, rider_id, rider_accepted_at FROM orders WHERE id = :id")
                .param("id", order).query().singleRow())
                .containsEntry("version", 3L).containsEntry("rider_id", winner).hasEntrySatisfying("rider_accepted_at",
                        value -> assertThat(value).isNotNull());
        assertThat(jdbc.sql("SELECT action, actor_id, actor_role, rider_id, expected_version, request_id "
                        + "FROM order_event WHERE order_id = :id").param("id", order).query().singleRow())
                .containsEntry("action", "ASSIGN").containsEntry("actor_role", "RIDER")
                .containsEntry("actor_id", winner).containsEntry("rider_id", winner)
                .containsEntry("expected_version", 2L).containsEntry("request_id", winningAction.get("requestId"));
        assertThat(assignmentEvents(order)).singleElement().satisfies(event -> {
            assertThat(event.eventSequence()).isEqualTo(1);
            assertThat(event.aggregateVersion()).isEqualTo(3);
            assertThat(event.correlationId()).isEqualTo(winningAction.get("requestId"));
            assertThat(event.payload()).isEqualTo(json.createObjectNode().put("assignmentId", assignmentId));
        });
        mvc.perform(get("/api/v1/orders/{id}", order).param("view", "DISPATCH").header(AUTHORIZATION, dispatcher))
                .andExpect(status().isOk()).andExpect(jsonPath("$.dispatchStatus").value("ASSIGNED"))
                .andExpect(jsonPath("$.deliveryAddress").doesNotHaveJsonPath());
        mvc.perform(get("/api/v1/orders/{id}", order).param("view", "DISPATCH").header(AUTHORIZATION, otherDispatcher))
                .andExpect(status().isNotFound());
        mvc.perform(get("/orders/{id}", order).header(AUTHORIZATION, token(loser))).andExpect(status().isNotFound());
    }

    @Test
    void concurrentOrdersCannotReserveTheSameRiderTwice() throws Exception {
        setAvailability(firstRider, site, true).andExpect(status().isOk());
        UUID first = issue(order, firstRider);
        UUID second = issue(order(), firstRider);
        assertThat(race("SELECT id FROM usuario WHERE id = :id FOR UPDATE", firstRider, "%select id from usuario%for update%",
                () -> statusCode(firstRider, first, action("ACCEPT")), () -> statusCode(firstRider, second, action("ACCEPT"))))
                .containsExactlyInAnyOrder(200, 422);
        assertThat(jdbc.sql("""
                SELECT count(*) FROM dispatch_offer WHERE rider_id = :rider AND assignment_id IS NOT NULL AND released_at IS NULL
                """).param("rider", firstRider).query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void legacyAssignCannotRaceWithOffersAndUnassignPreservesHistoryForReassignment() throws Exception {
        String admin = adminToken();
        setAvailability(firstRider, site, true).andExpect(status().isOk());
        setAvailability(secondRider, site, true).andExpect(status().isOk());
        UUID offer = issue(order, firstRider);
        var accept = action("ACCEPT");
        var legacy = Map.of("action", "ASSIGN", "requestId", UUID.randomUUID(), "expectedVersion", 1, "riderId", secondRider);
        assertThat(race("SELECT id FROM orders WHERE id = :id FOR UPDATE", order, "%orders%for%update%",
                () -> statusCode(firstRider, offer, accept),
                () -> legacyAction(admin, order, legacy).andReturn().getResponse().getStatus())).containsExactly(200, 409);

        legacyAction(admin, order(), Map.of("action", "ASSIGN", "requestId", UUID.randomUUID(),
                "expectedVersion", 1, "riderId", firstRider)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("order.assignment-via-dispatch"));
        String oldAssignment = assignmentEvents(order).getFirst().payload().path("assignmentId").stringValue();
        var unassign = Map.of("action", "UNASSIGN", "requestId", UUID.randomUUID(), "expectedVersion", 2, "reason", "Reasignar");
        legacyAction(dispatcher, order, unassign).andExpect(status().isForbidden());
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            assertThatCode(() -> legacyAction(admin, order, unassign).andExpect(status().isOk()))
                    .doesNotThrowAnyException();
            assertReleased(offer);
            tx.setRollbackOnly();
        });
        assertThat(jdbc.sql("SELECT released_at FROM dispatch_offer WHERE id = :id").param("id", offer)
                .query().singleRow()).containsEntry("released_at", null);
        legacyAction(admin, order, unassign).andExpect(status().isOk()).andExpect(jsonPath("$.riderAssigned").value(false));
        legacyAction(admin, order, unassign).andExpect(status().isOk()).andExpect(jsonPath("$.version").value(3));
        assertReleased(offer);
        mvc.perform(get("/orders/{id}", order).header(AUTHORIZATION, token(firstRider))).andExpect(status().isNotFound());

        UUID newOffer = offerId(issue(dispatcher, order, issueBody(secondRider, 3, UUID.randomUUID()))
                .andExpect(status().isCreated()));
        respond(mvc, secondRider, newOffer, action("ACCEPT")).andExpect(status().isOk());
        respond(mvc, firstRider, offer, accept).andExpect(status().isOk())
                .andExpect(jsonPath("$.assignmentId").value(oldAssignment));
        assertThat(assignmentEvents(order)).extracting(OrderEvent::aggregateVersion).containsExactly(2L, 4L);
        UUID firstRiderNextOffer = issue(order(), firstRider);
        respond(mvc, firstRider, firstRiderNextOffer, action("ACCEPT")).andExpect(status().isOk());
    }

    @Test
    void closesBothAnActiveReservationAndUnansweredOffersThroughTheOrderWriter() throws Exception {
        String admin = adminToken();
        setAvailability(firstRider, site, true).andExpect(status().isOk());
        UUID accepted = issue(order, firstRider);
        respond(mvc, firstRider, accepted, action("ACCEPT")).andExpect(status().isOk());
        legacyAction(admin, order, Map.of("action", "CANCEL", "requestId", UUID.randomUUID(),
                "expectedVersion", 2, "reason", "Cierre sintético")).andExpect(status().isOk());
        assertReleased(accepted);
        mvc.perform(get("/orders/{id}", order).header(AUTHORIZATION, token(firstRider))).andExpect(status().isOk())
                .andExpect(jsonPath("$.deliveryAddress").doesNotExist());

        long secondOrder = order();
        UUID pending = issue(secondOrder, firstRider);
        legacyAction(admin, secondOrder, Map.of("action", "CANCEL", "requestId", UUID.randomUUID(),
                "expectedVersion", 1, "reason", "Cierre sin rider")).andExpect(status().isOk());
        assertThat(storedStatus(pending)).isEqualTo("INVALIDATED");
        respond(mvc, firstRider, pending, action("ACCEPT")).andExpect(status().isConflict());
    }

    @Test
    void acceptedReadyOrderCanBeDeliveredAndFreesRiderCapacity() throws Exception {
        setAvailability(firstRider, site, true).andExpect(status().isOk());
        jdbc.sql("UPDATE orders SET state_order = 'READY' WHERE id = :id").param("id", order).update();
        UUID offer = issue(order, firstRider);
        respond(mvc, firstRider, offer, action("ACCEPT")).andExpect(status().isOk());
        String rider = token(firstRider);
        legacyAction(rider, order, orderCommand("PICK_UP", 2)).andExpect(status().isOk());
        assertThat(storedStatus(offer)).isEqualTo("ACCEPTED");
        legacyAction(rider, order, orderCommand("DELIVER", 3)).andExpect(status().isOk());
        assertReleased(offer);
        UUID next = issue(order(), firstRider);
        respond(mvc, firstRider, next, action("ACCEPT")).andExpect(status().isOk());
    }

    @Test
    void acceptanceRequiresCurrentSiteAndARealRiderWithTheRole() throws Exception {
        setAvailability(firstRider, site, true).andExpect(status().isOk());
        UUID offer = issue(order, firstRider);
        jdbc.sql("UPDATE restaurant SET active = false WHERE id = :site").param("site", site).update();
        respond(mvc, firstRider, offer, action("ACCEPT")).andExpect(status().isConflict());
        jdbc.sql("UPDATE restaurant SET active = true WHERE id = :site").param("site", site).update();
        jdbc.sql("UPDATE user_roles SET roles = :role WHERE user_id = :rider")
                .param("role", UserRole.CLIENT.ordinal()).param("rider", firstRider).update();
        respond(mvc, firstRider, offer, action("ACCEPT")).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("dispatch.rider-unavailable"));
        assertThat(storedStatus(offer)).isEqualTo("PENDING");
        assertThat(assignmentEvents(order)).isEmpty();
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "EVT01_KAFKA_HOME", matches = ".+")
    void publishesRealAssignmentWithTheOrderKeyAndNoPersonalData(@TempDir Path temp) throws Exception {
        UUID checkoutId = UUID.randomUUID();
        jdbc.sql("""
                UPDATE orders SET verified_payment = true, state_order = 'PENDING', version = 0,
                    accept_by = statement_timestamp() + interval '10 minutes' WHERE id = :id
                """).param("id", order).update();
        new TransactionTemplate(transactions).executeWithoutResult(tx -> outbox.append(
                new OrderEvent(UUID.randomUUID(), "order.created", 1, Long.toString(order), 0, 1, Instant.now(),
                        checkoutId, json.createObjectNode().put("state", "PENDING"))));
        long kitchen = dispatcher(site);
        jdbc.sql("""
                INSERT INTO restaurant_membership (id, user_id, restaurant_id, role)
                VALUES (gen_random_uuid(), :user, :site, 'KITCHEN')
                """).param("user", kitchen).param("site", site).update();
        mvc.perform(post("/api/v1/orders/{id}/actions", order).header(AUTHORIZATION, token(kitchen))
                        .contentType(APPLICATION_JSON).content(json.writeValueAsBytes(orderCommand("ACCEPT", 0))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.state").value("IN_KITCHEN"));
        setAvailability(firstRider, site, true).andExpect(status().isOk());
        var accept = action("ACCEPT");
        var response = respond(mvc, firstRider, issue(order, firstRider), accept).andExpect(status().isOk())
                .andReturn().getResponse();
        String assignmentId = json.readTree(response.getContentAsByteArray()).get("assignmentId").stringValue();
        int pending = jdbc.sql("SELECT count(*) FROM order_event_outbox WHERE published_at IS NULL").query(Integer.class).single();

        try (var broker = new LocalKafka(temp)) {
            broker.start();
            broker.createTopic();
            var producer = broker.producerFactory();
            var metrics = new SimpleMeterRegistry();
            try {
                var relay = new OrderEventRelay(outbox, new KafkaTemplate<>(producer), transactions, metrics);
                for (int published = 0; published < pending; published++) {
                    assertThat(relay.publishNext()).isTrue();
                }
                assertThat(relay.publishNext()).isFalse();
                var records = broker.readRecords(pending).stream()
                        .filter(record -> record.key().equals(Long.toString(order))).toList();
                var events = records.stream().map(record -> eventJson.read(record.value())).toList();
                assertThat(events).extracting(OrderEvent::eventType)
                        .containsExactly("order.created", "order.state-changed", "dispatch.assignment-accepted");
                assertThat(events).extracting(OrderEvent::eventSequence).containsExactly(1L, 2L, 3L);
                assertThat(events.getLast().aggregateVersion()).isEqualTo(2);
                assertThat(events.getLast().correlationId()).isEqualTo(accept.get("requestId"));
                assertThat(events.getLast().payload()).isEqualTo(json.createObjectNode().put("assignmentId", assignmentId));
            } finally {
                producer.destroy();
                metrics.close();
            }
        }
    }

    @Test
    void rollsBackOrderAuditOutboxAndReservationTogetherAndCanRetry() throws Exception {
        setAvailability(firstRider, site, true).andExpect(status().isOk());
        setAvailability(secondRider, site, true).andExpect(status().isOk());
        UUID offer = issue(order, firstRider);
        UUID competitor = issue(order, secondRider);
        var accept = action("ACCEPT");
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            assertThatCode(() -> respond(mvc, firstRider, offer, accept).andExpect(status().isOk()))
                    .doesNotThrowAnyException();
            assertThat(storedStatus(offer)).isEqualTo("ACCEPTED");
            assertThat(storedStatus(competitor)).isEqualTo("INVALIDATED");
            assertThat(assignmentEvents(order)).hasSize(1);
            tx.setRollbackOnly();
        });
        assertThat(storedStatus(offer)).isEqualTo("PENDING");
        assertThat(storedStatus(competitor)).isEqualTo("PENDING");
        assertThat(assignmentEvents(order)).isEmpty();
        assertThat(jdbc.sql("SELECT rider_id, version FROM orders WHERE id = :id").param("id", order).query().singleRow())
                .containsEntry("version", 1L).containsEntry("rider_id", null);
        assertThat(jdbc.sql("SELECT count(*) FROM order_event WHERE order_id = :id").param("id", order)
                .query(Long.class).single()).isZero();
        respond(mvc, firstRider, offer, accept).andExpect(status().isOk());
        assertThat(storedStatus(competitor)).isEqualTo("INVALIDATED");
    }

    @Test
    void expiryIsEnforcedBeforeTheWorkerAndRecoveredOnAnotherStartupWithTheRealWriter() throws Exception {
        setAvailability(firstRider, site, true).andExpect(status().isOk());
        UUID due = issue(order, firstRider);
        UUID fresh = issue(order(), firstRider);
        jdbc.sql("UPDATE dispatch_offer SET expires_at = statement_timestamp() - interval '1 second' WHERE id = :id")
                .param("id", due).update();
        respond(mvc, firstRider, due, action("ACCEPT")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("dispatch.offer-closed"));
        mvc.perform(get(ORDERS, order).header(AUTHORIZATION, dispatcher))
                .andExpect(jsonPath("$.items[0].status").value("EXPIRED")).andExpect(jsonPath("$.items[0].version").value(1));
        assertThat(storedStatus(due)).isEqualTo("PENDING");
        assertThat(assignmentEvents(order)).isEmpty();

        try (var restarted = new SpringApplicationBuilder(LuxurydeliveryApplication.class).profiles("postgres", "dispatch")
                .run("--server.address=127.0.0.1", "--server.port=0", "--spring.jpa.show-sql=false",
                        "--jwt.secret=" + env.getRequiredProperty("jwt.secret"),
                        "--app.dispatch.expiry-delay-ms=100")) {
            await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(storedStatus(due)).isEqualTo("EXPIRED"));
            assertThat(jdbc.sql("SELECT version FROM dispatch_offer WHERE id = :id").param("id", due)
                    .query(Long.class).single()).isEqualTo(1);
            MockMvc restoredMvc = MockMvcBuilders.webAppContextSetup((WebApplicationContext) restarted)
                    .apply(springSecurity()).build();
            restoredMvc.perform(get(MINE).header(AUTHORIZATION, token(firstRider)))
                    .andExpect(jsonPath("$.items.length()").value(1))
                    .andExpect(jsonPath("$.items[0].offerId").value(fresh.toString()));
            respond(restoredMvc, firstRider, fresh, action("ACCEPT")).andExpect(status().isOk());
            assertThat(storedStatus(fresh)).isEqualTo("ACCEPTED");
        }
    }

    private List<Integer> race(String holdQuery, long id, String lockQuery, Callable<Integer> one, Callable<Integer> two)
            throws Exception {
        var start = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var requests = new TransactionTemplate(transactions).execute(transaction -> {
                jdbc.sql(holdQuery).param("id", id).query(Long.class).single();
                var first = pool.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    return one.call();
                });
                var second = pool.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    return two.call();
                });
                await().atMost(Duration.ofSeconds(5)).until(() -> jdbc.sql("""
                        SELECT count(*) = 2 FROM pg_stat_activity WHERE datname = current_database()
                                       AND wait_event_type = 'Lock' AND query ILIKE :query
                        """).param("query", lockQuery).query(Boolean.class).single());
                return List.of(first, second);
            });
            return List.of(requests.getFirst().get(15, TimeUnit.SECONDS), requests.getLast().get(15, TimeUnit.SECONDS));
        }
    }

    private long site() {
        return jdbc.sql("INSERT INTO restaurant (name, active, rating) VALUES ('Sede DSP sintética', true, 0) RETURNING id")
                .query(Long.class).single();
    }

    private long order() {
        return jdbc.sql("""
                INSERT INTO orders (restaurant_id, state_order, active, version, payment_status, delivery_street, create_date)
                VALUES (:site, 'IN_KITCHEN', true, 1, 'CAPTURED', 'Destino sintético privado', statement_timestamp())
                RETURNING id
                """).param("site", site).query(Long.class).single();
    }

    private long user(UserRole role) {
        long id = jdbc.sql("INSERT INTO usuario (username, active) VALUES (:name, true) RETURNING id")
                .param("name", UUID.randomUUID().toString()).query(Long.class).single();
        jdbc.sql("INSERT INTO user_roles VALUES (:id, :role)").param("id", id).param("role", role.ordinal()).update();
        return id;
    }

    private long dispatcher(long at) {
        long id = user(UserRole.EMPLOYEE);
        jdbc.sql("INSERT INTO employee (id, is_boss, restaurant_id) VALUES (:id, false, :site)")
                .param("id", id).param("site", at).update();
        jdbc.sql("""
                INSERT INTO restaurant_membership (id, user_id, restaurant_id, role)
                VALUES (gen_random_uuid(), :id, :site, 'DISPATCHER')
                """).param("id", id).param("site", at).update();
        return id;
    }

    private long rider(boolean grant) {
        long id = user(UserRole.RIDER);
        jdbc.sql("INSERT INTO rider (id, location) VALUES (:id, 'Ubicación sintética privada')").param("id", id).update();
        if (grant) {
            jdbc.sql("INSERT INTO global_role_grant (id, user_id, role) VALUES (gen_random_uuid(), :id, 'RIDER')")
                    .param("id", id).update();
        }
        return id;
    }

    private String token(long id) {
        return "Bearer " + jwt.generateToken(users.findById(id).orElseThrow());
    }

    private String adminToken() {
        long id = user(UserRole.ADMIN);
        jdbc.sql("INSERT INTO admin (id) VALUES (:id)").param("id", id).update();
        return token(id);
    }

    private Map<String, ?> orderCommand(String action, long version) {
        return Map.of("action", action, "requestId", UUID.randomUUID(), "expectedVersion", version);
    }

    private ResultActions legacyAction(String actor, long orderId, Map<String, ?> body) throws Exception {
        return mvc.perform(post("/orders/{id}/actions", orderId).header(AUTHORIZATION, actor)
                .contentType(APPLICATION_JSON).content(json.writeValueAsBytes(body)));
    }

    private ResultActions setAvailability(long user, Long at, boolean available) throws Exception {
        var request = put(AVAILABILITY).header(AUTHORIZATION, token(user)).contentType(APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("available", available)));
        if (at != null) {
            request.param("restaurantId", at.toString());
        }
        return mvc.perform(request);
    }

    private void assertEligibleRidersNotFound(long restaurantId, String actor) throws Exception {
        mvc.perform(get(ELIGIBLE_RIDERS, restaurantId).header(AUTHORIZATION, actor))
                .andExpect(status().isNotFound())
                .andExpect(header().string(CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.code").value("dispatch.not-found"));
    }

    private ResultActions eligiblePage(int page, int size) throws Exception {
        return mvc.perform(get(ELIGIBLE_RIDERS, site).header(AUTHORIZATION, dispatcher)
                .param("page", Integer.toString(page)).param("size", Integer.toString(size)));
    }

    private void assertEligiblePage(ResultActions result, int page, int size, boolean hasNext, List<Long> riders)
            throws Exception {
        var items = riders.stream().map(id -> Map.of("riderId", id.toString())).toList();
        String expected = json.writeValueAsString(Map.of("items", items, "page", page, "size", size, "hasNext", hasNext));
        result.andExpect(status().isOk()).andExpect(header().string(CACHE_CONTROL, "no-store"))
                .andExpect(content().json(expected, JsonCompareMode.STRICT));
    }

    private ResultActions issue(String actor, long orderId, Map<String, ?> body) throws Exception {
        return mvc.perform(post(ORDERS, orderId).header(AUTHORIZATION, actor).contentType(APPLICATION_JSON)
                .content(json.writeValueAsBytes(body)));
    }

    private UUID issue(long orderId, long riderId) throws Exception {
        return offerId(issue(dispatcher, orderId, issueBody(riderId, 1, UUID.randomUUID())).andExpect(status().isCreated()));
    }

    private Map<String, ?> issueBody(long riderId, long version, UUID requestId) {
        return Map.of("riderId", String.valueOf(riderId), "requestId", requestId, "expectedVersion", version);
    }

    private Map<String, ?> action(String action) {
        return Map.of("action", action, "requestId", UUID.randomUUID(), "expectedVersion", 0);
    }

    private ResultActions respond(MockMvc backend, long riderId, UUID offer, Map<String, ?> body) throws Exception {
        return backend.perform(post(ACTION, offer).header(AUTHORIZATION, token(riderId)).contentType(APPLICATION_JSON)
                .content(json.writeValueAsBytes(body)));
    }

    private int statusCode(long riderId, UUID offer, Map<String, ?> action) throws Exception {
        return respond(mvc, riderId, offer, action).andReturn().getResponse().getStatus();
    }

    private UUID offerId(ResultActions result) throws Exception {
        return UUID.fromString(json.readTree(result.andReturn().getResponse().getContentAsByteArray()).get("offerId").asText());
    }

    private String storedStatus(UUID offer) {
        return jdbc.sql("SELECT status FROM dispatch_offer WHERE id = :id").param("id", offer).query(String.class).single();
    }

    private void assertReleased(UUID offer) {
        assertThat(jdbc.sql("""
                SELECT status = 'ACCEPTED' AND assignment_id IS NOT NULL AND released_at IS NOT NULL
                FROM dispatch_offer WHERE id = :id
                """).param("id", offer).query(Boolean.class).single()).isTrue();
    }

    private List<OrderEvent> assignmentEvents(long orderId) {
        return jdbc.sql("""
                SELECT envelope::text FROM order_event_outbox WHERE aggregate_id = :id
                AND envelope->>'eventType' = 'dispatch.assignment-accepted' ORDER BY event_sequence
                """).param("id", Long.toString(orderId)).query((row, i) -> eventJson.read(row.getString(1))).list();
    }
}
