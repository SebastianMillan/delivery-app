package com.deliverysl.luxurydelivery;

import com.deliverysl.luxurydelivery.order.repository.OrderRepository;
import com.deliverysl.luxurydelivery.user.model.AccessRole;
import com.deliverysl.luxurydelivery.user.service.AccessScopeService;
import com.deliverysl.luxurydelivery.utils.DefaultsIds;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ActiveProfiles("demo")
@SpringBootTest(properties = {
        "jwt.secret=local-test-signing-key-not-for-runtime",
        "app.auth.cookie-secure=true"
})
@AutoConfigureMockMvc
class OrderWorkflowTests {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JsonMapper json;

    @Autowired
    private OrderRepository orders;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private AccessScopeService access;

    @Test
    @Transactional
    void kitchenPaginatesEligibleOrdersWithStableTiesAndOnlyExposesItsPrivateFields() throws Exception {
        jdbc.sql("""
                INSERT INTO orders (id, version, active, state_order, payment_status, create_date,
                    restaurant_id, client_id, delivery_street, pickup_address, preparation_note)
                VALUES
                    (99001, 0, true, 'PENDING', 'AUTHORIZED', '2050-01-15T12:00:00Z', 101, 101, 'Destino A', 'Origen', 'Nota A'),
                    (99002, 0, true, 'PENDING', 'AUTHORIZED', '2050-01-15T12:00:00Z', 101, 101, 'Destino B', 'Origen', 'Nota B'),
                    (99003, 0, true, 'PENDING', 'NOT_TRACKED', '2050-01-15T12:01:00Z', 101, 101, 'Otro destino', 'Origen', 'Nota C')
                """).update();
        jdbc.sql("""
                INSERT INTO orderline (id, active, quantity, product_name, orders_id, product_id)
                VALUES (99001, true, 2, 'Plato congelado', 99002, 101),
                       (99002, true, 1, 'Otro plato', 99002, 102),
                       (99003, false, 1, 'Línea histórica retirada', 99002, 103)
                """).update();

        String kitchen = login("demo.cocina");
        mvc.perform(get("/api/v1/orders").header(HttpHeaders.AUTHORIZATION, kitchen)
                        .param("view", "KITCHEN").param("restaurantId", "101").param("state", "PENDING").param("size", "1"))
                .andExpect(status().isOk()).andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.page").value(0)).andExpect(jsonPath("$.size").value(1))
                .andExpect(jsonPath("$.hasNext").value(true)).andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].orderId").value("99002"))
                .andExpect(jsonPath("$.items[0].restaurantId").value("101"))
                .andExpect(jsonPath("$.items[0].view").value("KITCHEN"))
                .andExpect(jsonPath("$.items[0].acceptBy").value("2050-01-15T12:10:00Z"))
                .andExpect(jsonPath("$.items[0].availableActions", contains("ACCEPT", "REJECT")))
                .andExpect(jsonPath("$.items[0].lines.length()").value(2))
                .andExpect(jsonPath("$.items[0].lines[0].productId").value("101"))
                .andExpect(jsonPath("$.items[0].lines[0].name").value("Plato congelado"))
                .andExpect(jsonPath("$.items[0].deliveryAddress").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.items[0].pickupAddress").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.items[0].preparationNote").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.items[0].clientId").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.items[0].paymentStatus").doesNotHaveJsonPath());
        mvc.perform(get("/api/v1/orders").header(HttpHeaders.AUTHORIZATION, kitchen)
                        .param("view", "KITCHEN").param("state", "PENDING").param("page", "1").param("size", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].orderId").value("99001"));
        mvc.perform(get("/api/v1/orders/99003").header(HttpHeaders.AUTHORIZATION, kitchen).param("view", "KITCHEN"))
                .andExpect(status().isNotFound());
    }

    @Test
    @Transactional
    void operationalViewsUseEffectiveMembershipsAndHideOrdersOutsideTheirScope() throws Exception {
        mvc.perform(get("/api/v1/orders").param("view", "KITCHEN")).andExpect(status().isUnauthorized());
        String platformAdmin = login("demo.admin");
        mvc.perform(get("/api/v1/orders").header(HttpHeaders.AUTHORIZATION, platformAdmin).param("view", "KITCHEN"))
                .andExpect(status().isForbidden());

        // The employee's legacy restaurant is 102; their explicit dispatch membership is at 101.
        access.grantMembership(102L, 104L, 101L, AccessRole.DISPATCHER);
        String dispatch = login("demo.cocina.cadiz");
        mvc.perform(get("/api/v1/orders").header(HttpHeaders.AUTHORIZATION, dispatch)
                        .param("view", "DISPATCH").param("state", "READY").param("restaurantId", "101"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].orderId").value("203"))
                .andExpect(jsonPath("$.items[0].dispatchStatus").value("ASSIGNED"))
                .andExpect(jsonPath("$.items[0].lines").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.items[0].deliveryAddress").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.items[0].assignmentId").doesNotHaveJsonPath());
        mvc.perform(get("/api/v1/orders/202").header(HttpHeaders.AUTHORIZATION, dispatch).param("view", "DISPATCH"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.dispatchStatus").value("UNASSIGNED"));
        mvc.perform(get("/api/v1/orders/205").header(HttpHeaders.AUTHORIZATION, dispatch).param("view", "DISPATCH"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.dispatchStatus").value("CLOSED"));
        mvc.perform(get("/api/v1/orders/209").header(HttpHeaders.AUTHORIZATION, dispatch).param("view", "DISPATCH"))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/orders").header(HttpHeaders.AUTHORIZATION, dispatch)
                        .param("view", "DISPATCH").param("restaurantId", "102"))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/orders/201").header(HttpHeaders.AUTHORIZATION, dispatch).param("view", "KITCHEN"))
                .andExpect(status().isNotFound());
        access.revokeMembership(102L, 104L, 101L, AccessRole.DISPATCHER);
        mvc.perform(get("/api/v1/orders").header(HttpHeaders.AUTHORIZATION, dispatch).param("view", "DISPATCH"))
                .andExpect(status().isForbidden());
        access.grantMembership(102L, 104L, 101L, AccessRole.RESTAURANT_ADMIN);
        mvc.perform(get("/api/v1/orders/201").header(HttpHeaders.AUTHORIZATION, dispatch).param("view", "KITCHEN"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.availableActions").isEmpty());
    }

    @Test
    void operationalReadsValidatePageAndState() throws Exception {
        String kitchen = login("demo.cocina");
        mvc.perform(get("/api/v1/orders").header(HttpHeaders.AUTHORIZATION, kitchen)
                        .param("view", "KITCHEN").param("page", "2").param("size", "0"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.traceId").isString());
        mvc.perform(get("/api/v1/orders").header(HttpHeaders.AUTHORIZATION, kitchen)
                        .param("view", "KITCHEN").param("state", "UNKNOWN"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/orders").header(HttpHeaders.AUTHORIZATION, kitchen)
                        .param("view", "KITCHEN").param("page", "999").param("size", "20"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty())
                .andExpect(jsonPath("$.hasNext").value(false));
    }

    @Test
    @Transactional
    void v1KitchenWritesWithEffectiveSiteGrantWithoutWideningLegacyAuthorization() throws Exception {
        JsonNode pending = create(login("demo.catalogo"));
        long id = pending.path("id").asLong();
        var accept = command(pending, "ACCEPT");
        String kitchenAtOtherSite = login("demo.cocina.cadiz");
        String platformAdmin = login("demo.admin");
        mvc.perform(post("/api/v1/orders/{id}/actions", id).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsBytes(accept)))
                .andExpect(status().isUnauthorized());
        send("/api/v1/orders/" + id + "/actions", platformAdmin, accept).andExpect(status().isForbidden());
        send("/api/v1/orders/" + id + "/actions", kitchenAtOtherSite, accept).andExpect(status().isNotFound());

        access.grantMembership(102L, 104L, 101L, AccessRole.RESTAURANT_ADMIN);
        send("/api/v1/orders/" + id + "/actions", kitchenAtOtherSite, accept).andExpect(status().isNotFound());
        access.grantMembership(102L, 104L, 101L, AccessRole.KITCHEN);
        act(pending, kitchenAtOtherSite, accept).andExpect(status().isNotFound());
        send("/api/v1/orders/" + id + "/actions", kitchenAtOtherSite, accept)
                .andExpect(status().isOk()).andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.view").value("KITCHEN")).andExpect(jsonPath("$.state").value("IN_KITCHEN"))
                .andExpect(jsonPath("$.availableActions", contains("MARK_READY")))
                .andExpect(jsonPath("$.deliveryAddress").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.paymentStatus").doesNotHaveJsonPath());
        access.revokeMembership(102L, 104L, 101L, AccessRole.KITCHEN);
        send("/api/v1/orders/" + id + "/actions", kitchenAtOtherSite, accept).andExpect(status().isNotFound());
    }

    @Test
    @Transactional
    void v1RejectsFieldsAndActionsOutsideTheCutAndLetsOnlyTheOwnerCancel() throws Exception {
        String owner = login("demo.catalogo");
        String kitchen = login("demo.cocina");
        JsonNode pending = create(owner);
        String path = "/api/v1/orders/" + pending.path("id").asLong() + "/actions";
        var accept = command(pending, "ACCEPT");
        send(path, kitchen, accept.deepCopy().put("expectedVersion", 0.1)).andExpect(status().isBadRequest());
        send(path, kitchen, accept.deepCopy().put("restaurantId", "101")).andExpect(status().isBadRequest());
        for (String action : List.of("ASSIGN", "PICK_UP", "CONFIRM_REFUND")) {
            send(path, kitchen, accept.deepCopy().put("action", action)).andExpect(status().isBadRequest());
        }
        send(path, kitchen, command(pending, "DELAY").put("reason", "Demora").put("delayMinutes", 10))
                .andExpect(status().isUnprocessableContent());
        var cancel = command(pending, "CANCEL").put("reason", "Cambio de planes");
        send(path, login("demo.otrocliente"), cancel).andExpect(status().isNotFound());
        send(path, kitchen, cancel).andExpect(status().isForbidden());
        send(path, owner, cancel).andExpect(status().isOk())
                .andExpect(jsonPath("$.view").value("CLIENT")).andExpect(jsonPath("$.state").value("CANCELLED"))
                .andExpect(jsonPath("$.totals.totalMinor").value(5350))
                .andExpect(jsonPath("$.refundStatus").value("NONE"))
                .andExpect(jsonPath("$.riderId").doesNotHaveJsonPath());
        send(path, owner, cancel).andExpect(status().isOk()).andExpect(jsonPath("$.version").value(1));
    }

    @Test
    void quotesAvailableDishesAndDeliveryForTheSignedInCustomer() throws Exception {
        quote(login("demo.catalogo"), 101, 101, "41001")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].name").value("Arroz meloso de setas"))
                .andExpect(jsonPath("$.subtotal").value(49.00))
                .andExpect(jsonPath("$.deliveryFee").value(4.50))
                .andExpect(jsonPath("$.total").value(53.50))
                .andExpect(jsonPath("$.currency").value("EUR"))
                .andExpect(jsonPath("$.quoteKey").isNotEmpty());
    }

    @Test
    @Transactional
    void currentOrderShowsOnlyTheCustomersLatestNonFinalOrder() throws Exception {
        String customer = login("demo.otrocliente");
        String otherCustomer = login("demo.catalogo");
        mvc.perform(get("/orders/current")).andExpect(status().isUnauthorized());
        mvc.perform(get("/orders/current").header(HttpHeaders.AUTHORIZATION, login("demo.admin")))
                .andExpect(status().isForbidden());
        mvc.perform(get("/orders/current").header(HttpHeaders.AUTHORIZATION, otherCustomer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id", not(209)));

        JsonNode latest = create(customer);
        mvc.perform(get("/orders/current").header(HttpHeaders.AUTHORIZATION, customer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(latest.get("id").asLong()));
        act(latest, customer, command(latest, "CANCEL").put("reason", "Cambio de planes"))
                .andExpect(status().isOk());

        JsonNode pending = body(mvc.perform(get("/orders/current").header(HttpHeaders.AUTHORIZATION, customer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(209))
                .andExpect(jsonPath("$.stateOrder").value("PENDING")));
        act(pending, customer, command(pending, "CANCEL").put("reason", "Cambio de planes"))
                .andExpect(status().isOk());
        mvc.perform(get("/orders/current").header(HttpHeaders.AUTHORIZATION, customer))
                .andExpect(status().isNoContent());
    }

    @Test
    void createsAnUnassignedOrderAndReusesItWhenCheckoutIsRetried() throws Exception {
        String customer = login("demo.catalogo");
        var request = checkout(customer);
        JsonNode order = body(send("/orders", customer, request)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.stateOrder").value("PENDING"))
                .andExpect(jsonPath("$.paymentStatus").value("AUTHORIZED"))
                .andExpect(jsonPath("$.riderId").isEmpty())
                .andExpect(jsonPath("$.restaurantId").value(101))
                .andExpect(jsonPath("$.orderlineDTOList[0].unitPrice").value(24.50))
                .andExpect(jsonPath("$.deliveryAddress.postalCode").value("41001"))
                .andExpect(jsonPath("$.total").value(53.50)));
        JsonNode retried = body(send("/orders", customer, request).andExpect(status().isOk()));
        assertEquals(order.get("id"), retried.get("id"));
        mvc.perform(get("/orders/" + order.get("id").asLong()).header(HttpHeaders.AUTHORIZATION, customer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.history.length()").value(1));
    }

    @Test
    @Transactional
    void preservesCheckoutFingerprintsFromSpringBoot35() throws Exception {
        String customer = login("demo.catalogo");
        var cart = cart(101, 101, "41001");
        ((ObjectNode) cart.get("deliveryAddress")).put("instructions", "Entrada A/B\nPortería: \"sí\" 🔔");
        cart.put("preparationNote", "Sin ajo y sin azúcar");
        // Captured from the same checkout on Spring Boot 3.5.3 (4cc800f).
        var request = json.createObjectNode()
                .put("requestId", "c0b36142-33bd-412d-8a56-9cf199d53031")
                .put("quoteKey", "611c53fd319de2cfe332eaedaa2eb41fe70309d1dc4c3fa2c8298e786f0ddc20");
        request.set("cart", cart);

        JsonNode order = body(send("/orders", customer, request).andExpect(status().isCreated()));
        long id = order.get("id").asLong();
        assertEquals("d8551ff2398d7db03c7b1a465df90207f19a60af54a696576889835a8228e396",
                orders.findById(id).orElseThrow().getCheckoutFingerprint());
        send("/orders", customer, request)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id));
    }

    @Test
    void storesTheCustomerCartAndConsumesOnlyTheRevisionThatWasConfirmed() throws Exception {
        String customer = login("demo.catalogo");
        String otherCustomer = login("demo.otrocliente");
        String admin = login("demo.admin");
        ObjectNode item = json.createObjectNode().put("restaurantId", 101).put("productId", 101);

        mvc.perform(get("/cart")).andExpect(status().isUnauthorized());
        send("/cart/items", admin, item).andExpect(status().isForbidden());
        send("/cart/items", customer, item.deepCopy().put("restaurantId", 102))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("order.product-unavailable"));

        String firstRevision = body(send("/cart/items", customer, item).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].quantity").value(1))).get("revision").asText();
        String revision = body(send("/cart/items", customer, item).andExpect(status().isOk())
                .andExpect(jsonPath("$.subtotal").value(49.00))
                .andExpect(jsonPath("$.items[0].quantity").value(2))).get("revision").asText();

        send("/cart/items", customer, item.deepCopy().put("restaurantId", 102))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("cart.restaurant-mismatch"));
        mvc.perform(get("/cart").header(HttpHeaders.AUTHORIZATION, otherCustomer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
        var staleChange = json.createObjectNode().put("revision", firstRevision).put("quantity", 0);
        mvc.perform(put("/cart/items/101").header(HttpHeaders.AUTHORIZATION, customer)
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(staleChange)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("cart.changed"));

        ObjectNode request = checkout(customer).put("requestId", revision);
        send("/orders/from-cart", customer, request.deepCopy().put("requestId", firstRevision))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("cart.changed"));
        send("/orders/from-cart", customer, request.deepCopy().put("quoteKey", "0".repeat(64)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("order.quote-changed"));
        mvc.perform(get("/cart").header(HttpHeaders.AUTHORIZATION, customer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.revision").value(revision));

        var order = body(send("/orders/from-cart", customer, request).andExpect(status().isCreated())
                .andExpect(jsonPath("$.stateOrder").value("PENDING"))
                .andExpect(jsonPath("$.paymentStatus").value("AUTHORIZED")));
        mvc.perform(get("/cart").header(HttpHeaders.AUTHORIZATION, customer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
        detail(order, otherCustomer).andExpect(status().isNotFound());

        String newRevision = body(send("/cart/items", customer, item).andExpect(status().isOk()))
                .get("revision").asText();
        assertEquals(order.get("id"), body(send("/orders/from-cart", customer, request)
                .andExpect(status().isOk())).get("id"));
        mvc.perform(delete("/cart").param("revision", newRevision).header(HttpHeaders.AUTHORIZATION, customer))
                .andExpect(status().isNoContent());
    }

    @Test
    void completesKitchenDispatchPickupAndDeliveryAndAuditsEachActionOnlyOnce() throws Exception {
        String customer = login("demo.catalogo");
        String kitchen = login("demo.cocina");
        String admin = login("demo.admin");
        String rider = login("demo.reparto");
        JsonNode order = create(customer);

        JsonNode accepted = body(act(order, kitchen, "ACCEPT")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stateOrder").value("IN_KITCHEN"))
                .andExpect(jsonPath("$.paymentStatus").value("CAPTURED"))
                .andExpect(jsonPath("$.deliveryAddress").isEmpty()));
        act(accepted, customer, command(accepted, "CANCEL").put("reason", "Cambio de planes"))
                .andExpect(status().isConflict());
        var assignment = command(accepted, "ASSIGN").put("riderId", 105);
        JsonNode assigned = body(act(accepted, admin, assignment)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stateOrder").value("IN_KITCHEN"))
                .andExpect(jsonPath("$.riderAcceptedAt").isEmpty()));
        detail(assigned, rider).andExpect(status().isOk()).andExpect(jsonPath("$.deliveryAddress").isEmpty());

        JsonNode acknowledged = body(act(assigned, rider, "ACKNOWLEDGE_ASSIGNMENT")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deliveryAddress.postalCode").value("41001"))
                .andExpect(jsonPath("$.total").isEmpty())
                .andExpect(jsonPath("$.orderlineDTOList[0].unitPrice").isEmpty()));
        act(acknowledged, rider, "PICK_UP").andExpect(status().isConflict());
        JsonNode ready = body(act(acknowledged, kitchen, "MARK_READY").andExpect(status().isOk()));
        act(ready, rider, "DELIVER").andExpect(status().isConflict());
        JsonNode pickedUp = body(act(ready, rider, "PICK_UP")
                .andExpect(status().isOk()).andExpect(jsonPath("$.stateOrder").value("ON_DELIVERY")));

        var deliver = command(pickedUp, "DELIVER");
        act(pickedUp, rider, deliver).andExpect(status().isOk())
                .andExpect(jsonPath("$.stateOrder").value("DELIVERED"))
                .andExpect(jsonPath("$.deliveryAddress").isEmpty());
        act(pickedUp, rider, deliver).andExpect(status().isOk());
        detail(order, admin).andExpect(status().isOk())
                .andExpect(jsonPath("$.history.length()").value(7))
                .andExpect(jsonPath("$.history[6].action").value("DELIVER"))
                .andExpect(jsonPath("$.history[6].actorRole").value("RIDER"));
        detail(order, customer).andExpect(status().isOk())
                .andExpect(jsonPath("$.stateOrder").value("DELIVERED"))
                .andExpect(jsonPath("$.history[*].action", not(hasItem("ASSIGN"))));
    }

    @Test
    void handlesRejectionCancellationAndDeliveryIncidentsSeparatelyFromPayment() throws Exception {
        String customer = login("demo.catalogo");
        String kitchen = login("demo.cocina");
        String admin = login("demo.admin");
        String rider = login("demo.reparto");
        JsonNode pending = create(customer);
        act(pending, kitchen, "REJECT").andExpect(status().isBadRequest());
        act(pending, kitchen, command(pending, "REJECT").put("reason", "Plato agotado"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stateOrder").value("CANCELLED"))
                .andExpect(jsonPath("$.paymentStatus").value("RELEASED"));

        JsonNode otherOrder = create(customer);
        act(otherOrder, customer, command(otherOrder, "CANCEL").put("reason", "Cambio de planes"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.paymentStatus").value("RELEASED"));

        JsonNode inTransit = body(detail(204, rider).andExpect(status().isOk()));
        act(inTransit, admin, command(inTransit, "FAIL_DELIVERY").put("reason", "Entrega no disponible"))
                .andExpect(status().isConflict());
        JsonNode incident = body(act(inTransit, rider, command(inTransit, "REPORT_INCIDENT")
                        .put("reason", "El cliente no responde"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.incidentOpen").value(true))
                .andExpect(jsonPath("$.stateOrder").value("ON_DELIVERY")));
        act(incident, rider, "DELIVER").andExpect(status().isConflict());
        JsonNode failed = body(act(incident, admin, command(incident, "FAIL_DELIVERY")
                        .put("reason", "No se pudo contactar después de la espera"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stateOrder").value("NOT_DELIVERED"))
                .andExpect(jsonPath("$.paymentStatus").value("REFUND_PENDING")));
        act(failed, admin, "CONFIRM_REFUND").andExpect(status().isOk())
                .andExpect(jsonPath("$.paymentStatus").value("REFUNDED"))
                .andExpect(jsonPath("$.stateOrder").value("NOT_DELIVERED"));
    }

    @Test
    void separatesTheQueuesAndKeepsTheGenericWritesClosed() throws Exception {
        String customer = login("demo.catalogo");
        String otherCustomer = login("demo.otrocliente");
        String otherKitchen = login("demo.cocina.cadiz");
        String rider = login("demo.reparto");
        JsonNode order = create(customer);

        mvc.perform(get("/orders")).andExpect(status().isUnauthorized());
        detail(order, otherCustomer).andExpect(status().isNotFound());
        detail(order, otherKitchen).andExpect(status().isNotFound());
        detail(order, rider).andExpect(status().isNotFound());
        act(order, customer, "ACCEPT").andExpect(status().isForbidden());
        act(order, otherKitchen, "ACCEPT").andExpect(status().isNotFound());
        mvc.perform(get(path(order) + "/orderline").header(HttpHeaders.AUTHORIZATION, otherCustomer))
                .andExpect(status().isNotFound());
        mvc.perform(get(path(order) + "/orderline").header(HttpHeaders.AUTHORIZATION, customer))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].product").value("Arroz meloso de setas"));
        mvc.perform(put(path(order)).header(HttpHeaders.AUTHORIZATION, customer)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isMethodNotAllowed());
        mvc.perform(delete(path(order) + "/orderline/1").header(HttpHeaders.AUTHORIZATION, customer))
                .andExpect(status().isMethodNotAllowed());
        mvc.perform(get("/orders?state=PENDING").header(HttpHeaders.AUTHORIZATION, otherKitchen))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[*].id", hasItem(209)))
                .andExpect(jsonPath("$.content[*].id", not(hasItem(201))));
        mvc.perform(get("/orders").header(HttpHeaders.AUTHORIZATION, rider))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[*].id", hasItem(205)))
                .andExpect(jsonPath("$.content[*].id", not(hasItem(207))));
        mvc.perform(get("/orders/riders").header(HttpHeaders.AUTHORIZATION, customer))
                .andExpect(status().isForbidden());
    }

    @Test
    @Transactional
    void validatesCoverageAndAvailabilityAndRetainsHistoricalPricesWhenTheMenuChanges() throws Exception {
        String customer = login("demo.catalogo");
        String admin = login("demo.admin");
        quote(customer, 101, 101, "99999").andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("order.outside-delivery-area"));
        quote(customer, 101, 105, "41001").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("order.product-unavailable"));
        var invalid = cart(101, 101, "41001");
        invalid.putArray("items").addNull();
        send("/orders/quote", customer, invalid).andExpect(status().isBadRequest());

        var request = checkout(customer);
        JsonNode order = body(send("/orders", customer, request).andExpect(status().isCreated()));
        mvc.perform(put("/admin/catalog/food/101").header(HttpHeaders.AUTHORIZATION, admin)
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"name":"Arroz de temporada","price":31.50}
                                """))
                .andExpect(status().isNoContent());
        send("/orders", customer, request.deepCopy()
                .put("requestId", UUID.randomUUID().toString())).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("order.quote-changed"));
        detail(order, customer).andExpect(status().isOk())
                .andExpect(jsonPath("$.orderlineDTOList[0].product").value("Arroz meloso de setas"))
                .andExpect(jsonPath("$.orderlineDTOList[0].unitPrice").value(24.50))
                .andExpect(jsonPath("$.orderlineDTOList[0].allergens", hasItem("Lactosa")))
                .andExpect(jsonPath("$.total").value(53.50));
    }

    @Test
    void onlyOneConcurrentPickupOrReassignmentWins() throws Exception {
        String admin = login("demo.admin");
        String rider = login("demo.reparto.2");
        JsonNode order = body(detail(203, admin).andExpect(status().isOk()));
        var assign = command(order, "ASSIGN").put("riderId", 105);
        var pickup = command(order, "PICK_UP");
        var start = new CyclicBarrier(2);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var assignment = executor.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return act(order, admin, assign).andReturn().getResponse().getStatus();
            });
            var collection = executor.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return act(order, rider, pickup).andReturn().getResponse().getStatus();
            });
            int assigned = assignment.get(10, TimeUnit.SECONDS);
            int collected = collection.get(10, TimeUnit.SECONDS);
            assertTrue(List.of(200, 409).contains(assigned));
            assertTrue(List.of(200, 404, 409).contains(collected));
            assertTrue((assigned == 200) != (collected == 200));
            detail(order, admin).andExpect(status().isOk())
                    .andExpect(jsonPath("$.stateOrder").value(collected == 200 ? "ON_DELIVERY" : "READY"))
                    .andExpect(jsonPath("$.riderId").value(collected == 200 ? 106 : 105))
                    .andExpect(jsonPath("$.version").value(1));
        }
    }

    @Test
    void concurrentCheckoutRetriesCreateOneOrderAndDifferentDataCannotReuseTheRequestId() throws Exception {
        String customer = login("demo.catalogo");
        ObjectNode request = checkout(customer);
        var start = new CyclicBarrier(2);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Callable<MockHttpServletResponse> checkout = () -> {
                start.await(5, TimeUnit.SECONDS);
                return send("/orders", customer, request).andReturn().getResponse();
            };
            var first = executor.submit(checkout);
            var second = executor.submit(checkout);
            var left = first.get(10, TimeUnit.SECONDS);
            var right = second.get(10, TimeUnit.SECONDS);
            assertEquals(List.of(200, 201), Stream.of(left.getStatus(), right.getStatus()).sorted().toList());
            assertEquals(json.readTree(left.getContentAsString()).get("id"),
                    json.readTree(right.getContentAsString()).get("id"));
        }
        var changed = request.deepCopy();
        ((ObjectNode) changed.get("cart")).put("preparationNote", "Preparación diferente");
        send("/orders", customer, changed).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("order.request-id-reused"));
    }

    @Test
    @Transactional
    void pausingAStorePreventsNewCheckoutsWithoutHidingExistingOrders() throws Exception {
        String customer = login("demo.catalogo");
        String admin = login("demo.admin");
        JsonNode pending = create(customer);
        String endpoint = "/orders/restaurants/101/delivery-settings";
        var settings = (ObjectNode) body(mvc.perform(get(endpoint).header(HttpHeaders.AUTHORIZATION, admin))
                .andExpect(status().isOk()));
        settings.put("acceptingOrders", false);
        mvc.perform(put(endpoint).header(HttpHeaders.AUTHORIZATION, admin)
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(settings)))
                .andExpect(status().isNoContent());
        mvc.perform(put("/orders/restaurants/" + DefaultsIds.DEFAULT_RESTAURANT_ID + "/delivery-settings")
                        .header(HttpHeaders.AUTHORIZATION, admin).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsBytes(settings)))
                .andExpect(status().isForbidden());
        quote(customer, 101, 101, "41001").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("order.restaurant-closed"));
        detail(pending, customer).andExpect(status().isOk())
                .andExpect(jsonPath("$.stateOrder").value("PENDING"));
        mvc.perform(get("/orders?size=101").header(HttpHeaders.AUTHORIZATION, admin))
                .andExpect(status().isBadRequest());
    }

    @Test
    void publishesTheOrderContractInOpenApi() throws Exception {
        mvc.perform(get("/api-docs")).andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/orders'].post").exists())
                .andExpect(jsonPath("$.paths['/orders/{id}/actions'].post.security[0].bearerAuth").isArray())
                .andExpect(jsonPath("$.components.schemas.OrderCommand.required", hasItem("expectedVersion")))
                .andExpect(jsonPath("$.components.securitySchemes.bearerAuth.scheme").value("bearer"));
        JsonNode session = body(mvc.perform(post("/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"demo.admin","password":"SoloDemo24!"}
                                """))
                .andExpect(status().isCreated()));
        detail(201, "Bearer " + session.get("token").asText()).andExpect(status().isOk())
                .andExpect(jsonPath("$.acceptanceOverdue").value(true));
    }

    @Test
    void canDelayAndResolveAnIncidentAndRejectAStaleCommand() throws Exception {
        String admin = login("demo.admin");
        String kitchen = login("demo.cocina");
        JsonNode order = body(detail(202, kitchen).andExpect(status().isOk()));
        JsonNode delayed = body(act(order, kitchen, command(order, "DELAY").put("delayMinutes", 12)
                        .put("reason", "Cocción más lenta de lo habitual"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.stateOrder").value("IN_KITCHEN")));
        assertEquals(Instant.parse(order.get("estimatedUntil").asText()).plusSeconds(720),
                Instant.parse(delayed.get("estimatedUntil").asText()));
        act(order, kitchen, "MARK_READY").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("order.stale-version"));
        JsonNode incident = body(act(delayed, kitchen, command(delayed, "REPORT_INCIDENT")
                .put("reason", "Falta un envase")).andExpect(status().isOk()));
        act(incident, kitchen, "MARK_READY").andExpect(status().isConflict());
        JsonNode resolved = body(act(incident, admin, command(incident, "RESOLVE_INCIDENT")
                .put("reason", "Se ha repuesto el envase")).andExpect(status().isOk())
                .andExpect(jsonPath("$.incidentOpen").value(false)));
        act(resolved, kitchen, "MARK_READY").andExpect(status().isOk())
                .andExpect(jsonPath("$.stateOrder").value("READY"));
    }

    @Test
    void dispatchCanWithdrawAnAssignmentWithoutChangingTheKitchenState() throws Exception {
        String customer = login("demo.catalogo");
        String kitchen = login("demo.cocina");
        String admin = login("demo.admin");
        String rider = login("demo.reparto");
        JsonNode pending = create(customer);
        JsonNode accepted = body(act(pending, kitchen, "ACCEPT").andExpect(status().isOk()));

        mvc.perform(get("/orders/riders").header(HttpHeaders.AUTHORIZATION, admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].id", hasItem(105)))
                .andExpect(jsonPath("$[*].id", not(hasItem(102))));
        act(accepted, admin, command(accepted, "ASSIGN").put("riderId", 102))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("order.rider-unavailable"));
        JsonNode assigned = body(act(accepted, admin, command(accepted, "ASSIGN").put("riderId", 105))
                .andExpect(status().isOk()));
        JsonNode acknowledged = body(act(assigned, rider, "ACKNOWLEDGE_ASSIGNMENT").andExpect(status().isOk()));
        act(acknowledged, admin, command(acknowledged, "ASSIGN").put("riderId", 105))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("order.rider-already-assigned"));

        act(acknowledged, admin, command(acknowledged, "UNASSIGN").put("reason", "Repartidor no disponible"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stateOrder").value("IN_KITCHEN"))
                .andExpect(jsonPath("$.riderAssigned").value(false))
                .andExpect(jsonPath("$.riderAcceptedAt").isEmpty());
        detail(acknowledged, rider).andExpect(status().isNotFound());
    }

    @Test
    void anIncidentRetryDoesNotOverwriteTheOriginalReasonOrExposeItToTheCustomer() throws Exception {
        String customer = login("demo.catalogo");
        String kitchen = login("demo.cocina");
        String admin = login("demo.admin");
        JsonNode order = create(customer);
        var report = command(order, "REPORT_INCIDENT").put("reason", "  Avería del horno  ");

        JsonNode opened = body(act(order, kitchen, report).andExpect(status().isOk())
                .andExpect(jsonPath("$.stateOrder").value("PENDING"))
                .andExpect(jsonPath("$.incidentOpen").value(true)));
        act(order, kitchen, report).andExpect(status().isOk()).andExpect(jsonPath("$.history.length()").value(2));
        act(order, kitchen, report.deepCopy().put("reason", "Falta un ingrediente"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("order.request-id-reused"));
        act(opened, kitchen, command(opened, "REPORT_INCIDENT").put("reason", "Falta un ingrediente"))
                .andExpect(status().isConflict());
        detail(order, admin).andExpect(status().isOk())
                .andExpect(jsonPath("$.incidentReason").value("Avería del horno"))
                .andExpect(jsonPath("$.history[1].actorRole").value("EMPLOYEE"));
        detail(order, customer).andExpect(status().isOk())
                .andExpect(jsonPath("$.incidentOpen").value(true))
                .andExpect(jsonPath("$.incidentReason").isEmpty())
                .andExpect(jsonPath("$.history[*].action", not(hasItem("REPORT_INCIDENT"))));
    }

    @Test
    void rejectsDuplicateItemsAndChecksThatDeliveryHasBeenConfigured() throws Exception {
        String customer = login("demo.catalogo");
        String admin = login("demo.admin");
        ObjectNode duplicate = cart(101, 101, "41001");
        duplicate.withArrayProperty("items").addObject().put("productId", 101).put("quantity", 1);
        send("/orders/quote", customer, duplicate).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("order.duplicate-product"));
        quote(customer, 101, 999, "41001").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("order.product-unavailable"));
        quote(customer, 999, 101, "41001").andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("order.restaurant-not-found"));
        quote(admin, 101, 101, "41001").andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("order.client-required"));
        mvc.perform(get("/orders/restaurants/103/delivery-settings").header(HttpHeaders.AUTHORIZATION, admin))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("order.delivery-settings-not-found"));
        mvc.perform(get("/orders/restaurants/101/delivery-settings").header(HttpHeaders.AUTHORIZATION, customer))
                .andExpect(status().isForbidden());
    }

    @Test
    void orderLineDetailsRemainScopedToTheirParentOrder() throws Exception {
        String customer = login("demo.catalogo");
        mvc.perform(get("/orders/201/orderline/enable").header(HttpHeaders.AUTHORIZATION, customer))
                .andExpect(status().isOk()).andExpect(jsonPath("$[*].id", hasItem(201)));
        mvc.perform(get("/orders/201/orderline/201").header(HttpHeaders.AUTHORIZATION, customer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.product").value("Arroz meloso de setas"));
        mvc.perform(get("/orders/201/orderline/202").header(HttpHeaders.AUTHORIZATION, customer))
                .andExpect(status().isNotFound());
        mvc.perform(get("/orders/enable?state=CANCELLED").header(HttpHeaders.AUTHORIZATION, customer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.content[*].id", hasItem(206)));
    }

    private JsonNode create(String customer) throws Exception {
        return body(send("/orders", customer, checkout(customer)).andExpect(status().isCreated()));
    }

    private ObjectNode command(JsonNode order, String action) {
        return json.createObjectNode().put("requestId", UUID.randomUUID().toString())
                .put("expectedVersion", order.get("version").asLong()).put("action", action);
    }

    private ResultActions act(JsonNode order, String token, String action) throws Exception {
        return act(order, token, command(order, action));
    }

    private ResultActions act(JsonNode order, String token, JsonNode command) throws Exception {
        return send(path(order) + "/actions", token, command);
    }

    private ResultActions detail(JsonNode order, String token) throws Exception {
        return detail(order.get("id").asLong(), token);
    }

    private ResultActions detail(long id, String token) throws Exception {
        return mvc.perform(get("/orders/" + id).header(HttpHeaders.AUTHORIZATION, token));
    }

    private String path(JsonNode order) {
        return "/orders/" + order.get("id").asLong();
    }

    private ObjectNode checkout(String customer) throws Exception {
        JsonNode result = body(quote(customer, 101, 101, "41001").andExpect(status().isOk()));
        ObjectNode request = json.createObjectNode()
                .put("requestId", UUID.randomUUID().toString())
                .put("quoteKey", result.get("quoteKey").asText());
        request.set("cart", cart(101, 101, "41001"));
        return request;
    }

    private JsonNode body(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsString());
    }

    private ResultActions quote(String customer, int restaurant, int product, String postalCode) throws Exception {
        return send("/orders/quote", customer, cart(restaurant, product, postalCode));
    }

    private ObjectNode cart(int restaurant, int product, String postalCode) throws Exception {
        return (ObjectNode) json.readTree("""
                {
                  "restaurantId": %d,
                  "items": [{"productId": %d, "quantity": 2}],
                  "deliveryAddress": {"street": "Calle de prueba 12, 2º A", "city": "Sevilla", "postalCode": "%s"}
                }
                """.formatted(restaurant, product, postalCode));
    }

    private ResultActions send(String path, String token, JsonNode body) throws Exception {
        return mvc.perform(post(path).header(HttpHeaders.AUTHORIZATION, token)
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(body)));
    }

    private String login(String user) throws Exception {
        String response = mvc.perform(post("/auth/session/login").header("X-Session-Request", "1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"%s","password":"SoloDemo24!"}
                                """.formatted(user)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return "Bearer " + json.readTree(response).get("accessToken").asText();
    }
}
