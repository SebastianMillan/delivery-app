package com.deliverysl.luxurydelivery.geo;

import com.deliverysl.luxurydelivery.coverage.service.VerifiedDeliveryCoverage.VerifiedPoint;
import com.deliverysl.luxurydelivery.geo.service.VerifiedAddressResolver;
import com.deliverysl.luxurydelivery.security.jwt.access.JwtProvider;
import com.deliverysl.luxurydelivery.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.matchesPattern;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.times;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@EnabledIfSystemProperty(named = "geo01.postgres.tests", matches = "true")
@SpringBootTest(properties = {"jwt.secret=local-test-signing-key-not-for-runtime", "spring.jpa.show-sql=false"})
@ActiveProfiles({"postgres", "geo-sandbox"})
@AutoConfigureMockMvc
@Transactional
class PostgresVerifiedAddressTests {
    private static final String LIST = "/api/v1/catalog/restaurants";
    private static final String MENU = LIST + "/{restaurantId}/menu";

    @MockitoSpyBean private JdbcClient jdbc;
    @Autowired private MockMvc mvc;
    @Autowired private JsonMapper json;
    @Autowired private JwtProvider tokens;
    @Autowired private UserRepository users;
    @Autowired private VerifiedAddressResolver resolver;

    private long owner;
    private long otherCustomer;
    private long restaurantId;

    @BeforeEach
    void setUp() {
        owner = customer();
        otherCustomer = customer();
        restaurantId = jdbc.sql("""
                INSERT INTO delivery.restaurant(name, active, rating) VALUES ('Fixture GEO-01', true, 0) RETURNING id
                """).query(Long.class).single();
        jdbc.sql("INSERT INTO delivery.delivery_policy(restaurant_id, time_zone) VALUES (:id, 'UTC')")
                .param("id", restaurantId).update();
        jdbc.sql("""
                INSERT INTO delivery.delivery_opening
                SELECT :id, day, TIME '00:00', TIME '00:00' FROM generate_series(1, 7) AS day
                """).param("id", restaurantId).update();
        jdbc.sql("""
                INSERT INTO delivery.delivery_zone (restaurant_id, area, priority, fee, minimum_subtotal, lead_minutes)
                VALUES (:id, public.ST_Multi(public.ST_GeomFromText('POLYGON((0 0,4 0,4 4,0 4,0 0))', 4326)),
                        1, 2.50, 10.00, 40)
                """).param("id", restaurantId).update();
    }

    @Test
    void resolvesOnlyForTheOwnerAndHidesForeignIdsLikeUnknownIds() throws Exception {
        var id = verify("INSIDE");
        assertThat(resolver.resolve(id, owner)).hasValueSatisfying(address -> {
            assertThat(address.addressId()).isEqualTo(id);
            assertThat(address.street()).isEqualTo("Calle de Prueba 1");
            assertThat(address.city()).isEqualTo("Ciudad de Prueba");
            assertThat(address.postalCode()).isEqualTo("00000");
            assertThat(address.instructions()).isNotBlank();
            assertThat(address.point()).isEqualTo(new VerifiedPoint(2, 1));
        });
        assertThat(resolver.resolve(id, otherCustomer)).isEmpty();
        expectDestinationNotFound(check(otherCustomer, id));
        expectDestinationNotFound(check(owner, UUID.randomUUID()));
        check(owner, id).andExpect(status().isOk()).andExpect(jsonPath("$.eligible").value(true));
    }

    @Test
    void treatsThePolygonEdgeAsCoveredAndThePointJustOutsideAsUncovered() throws Exception {
        check(owner, verify("EDGE"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.eligible").value(true))
                .andExpect(jsonPath("$.currency").value("EUR"))
                .andExpect(jsonPath("$.deliveryFeeMinor").value(250))
                .andExpect(jsonPath("$.minimumSubtotalMinor").value(1000))
                .andExpect(jsonPath("$.window.startsAt").isString())
                .andExpect(jsonPath("$.window.endsAt").isString());
        check(owner, verify("OUTSIDE"))
                .andExpect(status().isOk())
                .andExpect(content().json("""
                        {"eligible":false,"reason":"OUTSIDE_ZONE"}
                        """, JsonCompareMode.STRICT));
    }

    @Test
    void readsAndPaginatesThePreciseMenuFromTheVerifiedPointInsteadOfAnyPostalCode() throws Exception {
        long category = addMenu();
        var addressId = verify("EDGE");
        mvc.perform(get(MENU, restaurantId).param("addressId", addressId.toString())
                        .param("categoryId", Long.toString(category)).param("search", "RROZ").param("size", "1")
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.coverageMode").value("VERIFIED_ADDRESS"))
                .andExpect(jsonPath("$.restaurant.deliveryStatus").value("OPEN"))
                .andExpect(jsonPath("$.restaurant.deliveryFeeMinor").value(250))
                .andExpect(jsonPath("$.restaurant.leadMinutes").value(40))
                .andExpect(jsonPath("$.items[0].name").value("Arroz A"))
                .andExpect(jsonPath("$.items[0].allergens[0]").value("Huevo"))
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.hasNext").value(true))
                .andExpect(jsonPath("$.addressId").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.deliveryAddress").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.point").doesNotHaveJsonPath());
        mvc.perform(get(MENU, restaurantId).param("addressId", addressId.toString()).param("page", "1")
                        .param("size", "1").header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].name").value("Arroz B"))
                .andExpect(jsonPath("$.hasNext").value(false));
        mvc.perform(get(MENU, restaurantId).param("postalCode", "00000")).andExpect(status().isNotFound());
        mvc.perform(get(MENU, restaurantId).param("postalCode", "41001"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.restaurant.deliveryFeeMinor").value(999));
    }

    @Test
    void preciseMenuDistinguishesDeliveryAvailabilityWithoutExposingForeignOrUncoveredAddresses() throws Exception {
        addMenu();
        var inside = verify("INSIDE");
        var outside = verify("OUTSIDE");
        expectMenuNotFound(menu(otherCustomer, inside, restaurantId));
        expectMenuNotFound(menu(owner, UUID.randomUUID(), restaurantId));
        expectMenuNotFound(menu(owner, outside, restaurantId));
        expectMenuNotFound(menu(owner, inside, 999999999999L));

        mvc.perform(get(MENU, restaurantId).param("addressId", inside.toString()).param("latitude", "1")
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                .andExpect(status().isBadRequest());
        long nonCustomer = user();
        jdbc.sql("INSERT INTO delivery.admin(id) VALUES (:id)").param("id", nonCustomer).update();
        menu(nonCustomer, inside, restaurantId).andExpect(status().isForbidden());

        jdbc.sql("""
                INSERT INTO delivery.delivery_closure
                VALUES (:id, CURRENT_TIMESTAMP - INTERVAL '1 hour', CURRENT_TIMESTAMP + INTERVAL '1 hour')
                """).param("id", restaurantId).update();
        menu(owner, inside, restaurantId).andExpect(status().isOk())
                .andExpect(jsonPath("$.coverageMode").value("VERIFIED_ADDRESS"))
                .andExpect(jsonPath("$.restaurant.deliveryStatus").value("CLOSED"))
                .andExpect(jsonPath("$.emptyState.code").value("DELIVERY_UNAVAILABLE"))
                .andExpect(jsonPath("$.items").isEmpty());
        jdbc.sql("UPDATE delivery.delivery_policy SET paused = true WHERE restaurant_id = :id")
                .param("id", restaurantId).update();
        menu(owner, outside, restaurantId).andExpect(status().isOk())
                .andExpect(jsonPath("$.restaurant.deliveryStatus").value("PAUSED"))
                .andExpect(jsonPath("$.restaurant.deliveryFeeMinor").isEmpty())
                .andExpect(jsonPath("$.hasNext").value(false))
                .andExpect(jsonPath("$.items").isEmpty());

        jdbc.sql("UPDATE delivery.restaurant SET active = false WHERE id = :id").param("id", restaurantId).update();
        expectMenuNotFound(menu(owner, inside, restaurantId));
    }

    @Test
    void filtersBeforePagingAndRunsOneCoverageQueryRegardlessOfPageSize() throws Exception {
        long type = jdbc.sql("INSERT INTO delivery.type(name, active) VALUES ('Cocina catálogo', true) RETURNING id")
                .query(Long.class).single();
        long outside = listSite("Lista A fuera", type);
        jdbc.sql("UPDATE delivery.delivery_zone SET area = public.ST_Translate(area, 10, 10) WHERE restaurant_id = :site")
                .param("site", outside).update();
        long paused = listSite("Lista B pausa", type);
        jdbc.sql("UPDATE delivery.delivery_policy SET paused = true WHERE restaurant_id = :site")
                .param("site", paused).update();
        long closed = listSite("Lista C cierre", type);
        jdbc.sql("""
                INSERT INTO delivery.delivery_closure
                VALUES (:site, CURRENT_TIMESTAMP - INTERVAL '1 hour', CURRENT_TIMESTAMP + INTERVAL '1 hour')
                """).param("site", closed).update();
        long noSchedule = listSite("Lista D sin horario", type);
        jdbc.sql("DELETE FROM delivery.delivery_opening WHERE restaurant_id = :site").param("site", noSchedule).update();
        long unpublished = listSite("Lista E sin carta", type);
        jdbc.sql("""
                UPDATE delivery.product SET menu_status = 'SOLD_OUT'
                WHERE category_id IN (SELECT id FROM delivery.category WHERE restaurant_id = :site)
                """).param("site", unpublished).update();
        long invalidZone = listSite("Lista F zona inválida", type);
        jdbc.sql("UPDATE delivery.delivery_policy SET time_zone = 'Invalid/Zone' WHERE restaurant_id = :site")
                .param("site", invalidZone).update();
        listSite("Lista G otro tipo", null);
        long first = listSite("Lista Z", type);
        long second = listSite("Lista Z", type);
        jdbc.sql("UPDATE delivery.delivery_policy SET time_zone = '+01:30' WHERE restaurant_id = :site")
                .param("site", first).update();
        jdbc.sql("UPDATE delivery.delivery_policy SET time_zone = 'UTC+01:30' WHERE restaurant_id = :site")
                .param("site", second).update();
        jdbc.sql("""
                INSERT INTO delivery.delivery_zone (restaurant_id, area, priority, fee, minimum_subtotal, lead_minutes)
                SELECT restaurant_id, area, 2, 1.25, 50.00, 25
                FROM delivery.delivery_zone WHERE restaurant_id = :site
                """).param("site", first).update();

        var id = verify("EDGE");
        var request = list(owner, id).param("typeId", Long.toString(type)).param("search", "  LiStA  ");
        clearInvocations(jdbc);
        mvc.perform(request.param("size", "1")).andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.coverageMode").value("VERIFIED_ADDRESS"))
                .andExpect(jsonPath("$.items[*].restaurantId", contains(Long.toString(first))))
                .andExpect(jsonPath("$.items[0].deliveryStatus").value("OPEN"))
                .andExpect(jsonPath("$.items[0].deliveryFeeMinor").value(125))
                .andExpect(jsonPath("$.items[0].leadMinutes").value(25))
                .andExpect(jsonPath("$.items[0].phone").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.addressId").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.hasNext").value(true));
        Mockito.verify(jdbc, times(3)).sql(anyString()); // Owner, configured zones, and paginated coverage.

        clearInvocations(jdbc);
        mvc.perform(list(owner, id).param("typeId", Long.toString(type)).param("search", "lista").param("size", "100"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].restaurantId", contains(Long.toString(first), Long.toString(second))))
                .andExpect(jsonPath("$.hasNext").value(false));
        Mockito.verify(jdbc, times(3)).sql(anyString());

        mvc.perform(list(owner, id).param("typeId", Long.toString(type)).param("size", "1").param("page", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].restaurantId", contains(Long.toString(second))))
                .andExpect(jsonPath("$.hasNext").value(false));
        mvc.perform(list(owner, id).param("search", "%"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.emptyState.code").value("NO_FILTER_RESULTS"));
        mvc.perform(list(owner, verify("OUTSIDE")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty())
                .andExpect(jsonPath("$.emptyState.code").value("NO_ADDRESS_RESULTS"));
    }

    @Test
    void listRequiresAnOwnedAddressAndDoesNotChangeTheAnonymousPostalLookup() throws Exception {
        long site = listSite("Sede consulta CP", null);
        var addressId = verify("INSIDE");
        for (var request : List.of(list(otherCustomer, addressId), list(owner, UUID.randomUUID()))) {
            mvc.perform(request).andExpect(status().isNotFound())
                    .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                    .andExpect(jsonPath("$.code").value("catalog.not-found"))
                    .andExpect(jsonPath("$.items").doesNotHaveJsonPath());
        }
        mvc.perform(get(LIST).param("addressId", addressId.toString())).andExpect(status().isUnauthorized());
        long nonCustomer = user();
        jdbc.sql("INSERT INTO delivery.admin(id) VALUES (:id)").param("id", nonCustomer).update();
        mvc.perform(list(nonCustomer, addressId)).andExpect(status().isForbidden());
        mvc.perform(list(owner, addressId).param("postalCode", "41001")).andExpect(status().isBadRequest());
        mvc.perform(list(owner, addressId).param("longitude", "0")).andExpect(status().isBadRequest());
        mvc.perform(get(LIST).param("postalCode", "41001").param("search", "Sede consulta CP"))
                .andExpect(status().isOk()).andExpect(content().json("""
                        {"coverageMode":"APPROXIMATE_POSTAL_CODE","currency":"EUR","page":0,"size":20,
                         "hasNext":false,"emptyState":null,"items":[{"restaurantId":"%d","name":"Sede consulta CP",
                         "description":null,"location":null,"image":null,"typeId":null,"cuisine":null,
                         "rating":0,"deliveryStatus":"OPEN","deliveryFeeMinor":999,"leadMinutes":75}]}
                        """.formatted(site), JsonCompareMode.STRICT));
    }

    private long listSite(String name, Long typeId) {
        long site = jdbc.sql("""
                INSERT INTO delivery.restaurant(name, active, rating, type_id, delivery_postal_code, delivery_accepting_orders,
                    delivery_opens_at, delivery_closes_at, delivery_fee, delivery_lead_minutes)
                VALUES (:name, true, 0, :typeId, '41001', true, '00:00', '00:00', 9.99, 75) RETURNING id
                """).param("name", name).param("typeId", typeId).query(Long.class).single();
        jdbc.sql("INSERT INTO delivery.delivery_policy SELECT :site, 'UTC', false").param("site", site).update();
        jdbc.sql("""
                INSERT INTO delivery.delivery_opening SELECT :site, day, TIME '00:00', TIME '00:00'
                FROM generate_series(1, 7) AS day
                """).param("site", site).update();
        jdbc.sql("""
                INSERT INTO delivery.delivery_zone (restaurant_id, area, priority, fee, minimum_subtotal, lead_minutes)
                SELECT :site, area, priority, fee, minimum_subtotal, lead_minutes
                FROM delivery.delivery_zone WHERE restaurant_id = :source
                """).param("site", site).param("source", restaurantId).update();
        jdbc.sql("""
                WITH category AS (
                    INSERT INTO delivery.category(restaurant_id, name, active, no_category)
                    VALUES (:site, 'Carta', true, false) RETURNING id
                ), product AS (
                    INSERT INTO delivery.product(category_id, name, active, price, menu_status)
                    SELECT id, 'Publicado', true, 12, 'PUBLISHED' FROM category RETURNING id
                )
                INSERT INTO delivery.food(id, calories, food_portion) SELECT id, 100, 'FULL' FROM product
                """).param("site", site).update();
        return site;
    }

    private MockHttpServletRequestBuilder list(long customerId, UUID addressId) {
        return get(LIST).param("addressId", addressId.toString()).header(HttpHeaders.AUTHORIZATION, bearer(customerId));
    }

    @Test
    void ambiguousAddressRequiresTheCustomerToSelectACandidate() throws Exception {
        var response = submit("AMBIGUOUS")
                .andExpect(status().is(422))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("geo.address-ambiguous"))
                .andExpect(jsonPath("$.addressId").doesNotExist())
                .andExpect(jsonPath("$.candidates.length()").value(2))
                .andReturn().getResponse().getContentAsString();
        assertThat(addressCount()).isZero();
        var selection = json.readTree(response).path("candidates").get(1).path("fixture").asString();
        assertThat(resolver.resolve(verify(selection), owner).orElseThrow().point()).isEqualTo(new VerifiedPoint(0, 2));
    }

    @Test
    void geocodingAndRoutingFailuresCannotCreateAnAddressAndCanBeRectified() throws Exception {
        submit("PROVIDER_UNAVAILABLE").andExpect(status().is(422))
                .andExpect(jsonPath("$.code").value("geo.geocoder-unavailable"))
                .andExpect(jsonPath("$.addressId").doesNotExist());
        submit("NO_ROUTE").andExpect(status().is(422))
                .andExpect(jsonPath("$.code").value("geo.route-unavailable"))
                .andExpect(jsonPath("$.addressId").doesNotExist());
        assertThat(addressCount()).isZero();

        submit("INSIDE").andExpect(status().isCreated())
                .andExpect(jsonPath("$.routeEstimate.minimumMinutes").value(8))
                .andExpect(jsonPath("$.routeEstimate.maximumMinutes").value(12));
        assertThat(addressCount()).isOne();
    }

    @Test
    void requiresAnAuthenticatedCustomerAndRejectsNonFixtureFields() throws Exception {
        for (String token : new String[]{"", "Bearer invalid"}) {
            mvc.perform(post("/api/v1/addresses").header(HttpHeaders.AUTHORIZATION, token))
                    .andExpect(status().isUnauthorized())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                    .andExpect(jsonPath("$.code").value("auth.session-required"))
                    .andExpect(jsonPath("$.traceId", matchesPattern("[0-9a-f]{32}")));
        }
        long nonCustomer = user();
        jdbc.sql("INSERT INTO delivery.admin(id) VALUES (:id)").param("id", nonCustomer).update();
        submitAs(nonCustomer, "{\"fixture\":\"INSIDE\"}").andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("access.forbidden"));
        for (String body : new String[]{
                "{\"fixture\":\"INSIDE\",\"latitude\":1}",
                "{\"fixture\":\"INSIDE\",\"userId\":\"" + otherCustomer + "\"}",
                "{\"fixture\":\"NOT_A_FIXTURE\"}", "{\"fixture\":0}"
        }) {
            submitAs(owner, body).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("request.invalid-body"));
        }
        assertThat(addressCount()).isZero();
    }

    private UUID verify(String fixture) throws Exception {
        var response = submit(fixture).andExpect(status().isCreated())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.point").doesNotExist()).andReturn().getResponse();
        return UUID.fromString(json.readTree(response.getContentAsString()).path("addressId").asString());
    }

    private ResultActions submit(String fixture) throws Exception {
        return submitAs(owner, "{\"fixture\":\"" + fixture + "\"}");
    }

    private ResultActions submitAs(long customerId, String jsonBody) throws Exception {
        return mvc.perform(post("/api/v1/addresses").header(HttpHeaders.AUTHORIZATION, bearer(customerId))
                .contentType(MediaType.APPLICATION_JSON).content(jsonBody));
    }

    private ResultActions check(long customerId, UUID addressId) throws Exception {
        return mvc.perform(post("/api/v1/coverage/checks").header(HttpHeaders.AUTHORIZATION, bearer(customerId))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"restaurantId\":\"%d\",\"addressId\":\"%s\"}".formatted(restaurantId, addressId)));
    }

    private ResultActions menu(long customerId, UUID addressId, long site) throws Exception {
        return mvc.perform(get(MENU, site).param("addressId", addressId.toString())
                .header(HttpHeaders.AUTHORIZATION, bearer(customerId)));
    }

    private void expectMenuNotFound(ResultActions response) throws Exception {
        response.andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(jsonPath("$.code").value("catalog.not-found"))
                .andExpect(jsonPath("$.detail").value("No hay una carta para esta sede y dirección. Revisa la dirección o elige otra sede."))
                .andExpect(jsonPath("$.restaurant").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.items").doesNotHaveJsonPath());
    }

    private long addMenu() {
        jdbc.sql("""
                UPDATE delivery.restaurant SET delivery_postal_code = '41001', delivery_accepting_orders = true,
                    delivery_opens_at = '00:00', delivery_closes_at = '00:00', delivery_fee = 9.99, delivery_lead_minutes = 75
                WHERE id = :id
                """).param("id", restaurantId).update();
        long category = jdbc.sql("""
                INSERT INTO delivery.category(restaurant_id, name, active, no_category)
                VALUES (:id, 'Carta GEO', true, false) RETURNING id
                """).param("id", restaurantId).query(Long.class).single();
        var products = jdbc.sql("""
                INSERT INTO delivery.product(category_id, name, active, price, menu_status)
                VALUES (:category, 'Arroz A', true, 12, 'PUBLISHED'), (:category, 'Arroz B', true, 14, 'PUBLISHED'),
                       (:category, 'Arroz agotado', true, 15, 'SOLD_OUT') RETURNING id
                """).param("category", category).query(Long.class).list();
        for (Long product : products) {
            jdbc.sql("INSERT INTO delivery.food(id, calories, food_portion) VALUES (:id, 300, 'FULL')")
                    .param("id", product).update();
        }
        jdbc.sql("""
                WITH allergen AS (INSERT INTO delivery.allergen(name, active) VALUES ('Huevo', true) RETURNING id)
                INSERT INTO delivery.product_allergen(product_id, allergen_id) SELECT :id, id FROM allergen
                """).param("id", products.getFirst()).update();
        return category;
    }

    private void expectDestinationNotFound(ResultActions response) throws Exception {
        response.andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("geo.destination-not-found"));
    }

    private long customer() {
        long id = user();
        jdbc.sql("INSERT INTO delivery.client(id) VALUES (:id)").param("id", id).update();
        jdbc.sql("INSERT INTO delivery.user_roles(user_id, roles) VALUES (:id, 1)").param("id", id).update();
        return id;
    }

    private long user() {
        return jdbc.sql("INSERT INTO delivery.usuario(username, active) VALUES (:name, true) RETURNING id")
                .param("name", "fixture-geo-" + UUID.randomUUID()).query(Long.class).single();
    }

    private long addressCount() {
        return jdbc.sql("SELECT count(*) FROM delivery.verified_delivery_address WHERE client_id = :id")
                .param("id", owner).query(Long.class).single();
    }

    private String bearer(long customerId) {
        return "Bearer " + tokens.generateToken(users.findById(customerId).orElseThrow());
    }
}
