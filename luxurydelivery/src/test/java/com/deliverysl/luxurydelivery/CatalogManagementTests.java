package com.deliverysl.luxurydelivery;

import com.deliverysl.luxurydelivery.product.model.Drink;
import com.deliverysl.luxurydelivery.product.model.Food;
import com.deliverysl.luxurydelivery.restaurant.model.Restaurant;
import com.deliverysl.luxurydelivery.user.service.AccessScopeService;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import static com.deliverysl.luxurydelivery.user.model.AccessRole.RESTAURANT_ADMIN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@ActiveProfiles("demo")
@SpringBootTest(properties = {"jwt.secret=local-test-signing-key-not-for-runtime", "spring.jpa.show-sql=false"})
@AutoConfigureMockMvc
@Transactional
class CatalogManagementTests {
    private static final String CATALOG = "/api/v1/catalog/restaurants";
    private static final String DISH = """
            {"name":"Tortilla de prueba","description":"Plato de la casa","priceMinorUnits":1200,
             "categoryId":"101","allergenIds":["101"],"calories":310,"portion":"FULL"}
            """;

    @Autowired private AccessScopeService access;
    @Autowired private EntityManager entities;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private MockMvc mvc;
    @Autowired private JsonMapper json;

    @Test
    void createsPublishesPausesAndSellsOutDishWithoutTouchingOtherMenusOrHistoricalOrders() throws Exception {
        access.grantMembership(102L, 103L, 101L, RESTAURANT_ADMIN);
        String operator = login("demo.cocina");
        String customer = login("demo.catalogo");
        String historicalOrder = mvc.perform(get("/orders/205").header(HttpHeaders.AUTHORIZATION, customer))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String otherMenu = nearby("11001").andReturn().getResponse().getContentAsString();

        var creation = mvc.perform(post(CATALOG + "/101/dishes").header(HttpHeaders.AUTHORIZATION, operator)
                        .contentType(MediaType.APPLICATION_JSON).content(DISH))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("DRAFT"))
                .andExpect(jsonPath("$.allergens", contains("Huevo")))
                .andReturn().getResponse().getContentAsString();
        String createdId = json.readTree(creation).get("productId").asText();
        nearby("41001").andExpect(jsonPath("$[*].menu[*].name", not(hasItem("Tortilla de prueba"))));
        publicMenu().andExpect(jsonPath("$.items").isEmpty());
        quote(customer, createdId).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("order.product-unavailable"));

        publication(operator, 101, createdId, "PUBLISHED").andExpect(status().isOk());
        nearby("41001").andExpect(jsonPath("$[*].menu[?(@.name == 'Tortilla de prueba')].allergens[*]", hasItem("Huevo")));
        publicMenu().andExpect(jsonPath("$.items[*].productId", contains(createdId)))
                .andExpect(jsonPath("$.items[0].allergens", contains("Huevo")));
        quote(customer, createdId).andExpect(status().isOk());
        mvc.perform(post("/cart/items").header(HttpHeaders.AUTHORIZATION, customer).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"restaurantId\":101,\"productId\":" + createdId + "}"))
                .andExpect(status().isOk());

        publication(operator, 101, createdId, "PAUSED").andExpect(status().isOk());
        nearby("41001").andExpect(jsonPath("$[*].menu[*].name", not(hasItem("Tortilla de prueba"))));
        publicMenu().andExpect(jsonPath("$.items").isEmpty());
        quote(customer, createdId).andExpect(status().isConflict());
        publication(operator, 101, createdId, "PUBLISHED").andExpect(status().isOk());
        publication(operator, 101, createdId, "SOLD_OUT").andExpect(status().isOk());
        publication(operator, 101, createdId, "SOLD_OUT").andExpect(status().isOk());
        nearby("41001").andExpect(jsonPath("$[*].menu[*].name", not(hasItem("Tortilla de prueba"))));
        publicMenu().andExpect(jsonPath("$.items").isEmpty());
        quote(customer, createdId).andExpect(status().isConflict());
        mvc.perform(get("/cart").header(HttpHeaders.AUTHORIZATION, customer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].available").value(false));

        publication(operator, 101, "102", "SOLD_OUT").andExpect(status().isOk());
        mvc.perform(get("/orders/205").header(HttpHeaders.AUTHORIZATION, customer))
                .andExpect(status().isOk()).andExpect(content().json(historicalOrder, JsonCompareMode.STRICT));
        nearby("11001").andExpect(content().json(otherMenu, JsonCompareMode.STRICT));
        entities.flush();
        assertThat(jdbc.queryForList("""
                select new_status from catalog_audit where actor_id = 103 and restaurant_id = 101 and product_id = ?
                """, String.class, Long.valueOf(createdId)))
                .containsExactlyInAnyOrder("DRAFT", "PUBLISHED", "PAUSED", "PUBLISHED", "SOLD_OUT");
    }

    @Test
    void enforcesEffectiveMembershipAndPaginatesOnlyTheOwnedMenu() throws Exception {
        String operator = login("demo.cocina");
        String platform = login("demo.admin");
        mvc.perform(get(CATALOG + "/101/products")).andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.traceId", matchesPattern("[0-9a-f]{32}")));
        publication(operator, 101, "101", "PAUSED").andExpect(status().isForbidden());
        publication(platform, 101, "101", "PAUSED").andExpect(status().isForbidden());
        access.grantMembership(102L, 103L, 101L, RESTAURANT_ADMIN);

        mvc.perform(get(CATALOG + "/101/products").header(HttpHeaders.AUTHORIZATION, operator).param("size", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.hasNext").value(true))
                .andExpect(jsonPath("$.items", hasSize(1)));
        mvc.perform(get(CATALOG + "/101/products").header(HttpHeaders.AUTHORIZATION, operator).param("search", "RROZ"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[*].productId", contains("101")))
                .andExpect(jsonPath("$.items[0].status").value("PUBLISHED")).andExpect(jsonPath("$.hasNext").value(false));
        mvc.perform(get(CATALOG + "/101/products").header(HttpHeaders.AUTHORIZATION, operator).param("search", "%"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
        mvc.perform(get(CATALOG + "/101/products").header(HttpHeaders.AUTHORIZATION, operator).param("size", "101"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.traceId").isNotEmpty());
        mvc.perform(get(CATALOG + "/102/products").header(HttpHeaders.AUTHORIZATION, operator))
                .andExpect(status().isNotFound());
        publication(operator, 102, "104", "PAUSED").andExpect(status().isNotFound());
        publication(operator, 101, "104", "PAUSED").andExpect(status().isNotFound());
        publication(operator, 101, "101", "UNKNOWN").andExpect(status().isBadRequest());
        mvc.perform(put(CATALOG + "/101/products/101/publication").header(HttpHeaders.AUTHORIZATION, operator)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":1}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post(CATALOG + "/101/dishes").header(HttpHeaders.AUTHORIZATION, operator)
                        .contentType(MediaType.APPLICATION_JSON).content(DISH.replace("1200", "1200.5")))
                .andExpect(status().isBadRequest());
        mvc.perform(post(CATALOG + "/101/dishes").header(HttpHeaders.AUTHORIZATION, operator)
                        .contentType(MediaType.APPLICATION_JSON).content(DISH.replace("\"categoryId\":\"101\"", "\"categoryId\":\"102\"")))
                .andExpect(status().isNotFound());
        mvc.perform(post(CATALOG + "/101/dishes").header(HttpHeaders.AUTHORIZATION, operator)
                        .contentType(MediaType.APPLICATION_JSON).content(DISH.replace("\"allergenIds\":[\"101\"]", "\"allergenIds\":[\"9999\"]")))
                .andExpect(status().isUnprocessableContent());
        mvc.perform(put("/admin/catalog/food/101/deactivate").header(HttpHeaders.AUTHORIZATION, operator))
                .andExpect(status().isForbidden());
        mvc.perform(put("/admin/catalog/food/101/deactivate").header(HttpHeaders.AUTHORIZATION, platform))
                .andExpect(status().isNoContent());
        publication(operator, 101, "101", "PUBLISHED").andExpect(status().isConflict());
        access.revokeMembership(102L, 103L, 101L, RESTAURANT_ADMIN);
        publication(operator, 101, "102", "PAUSED").andExpect(status().isForbidden());
        entities.flush();
        assertThat(jdbc.queryForObject("select count(*) from catalog_audit", Integer.class)).isZero();
    }

    @Test
    void onlyPlatformCanCreateAndDeactivateSitesAndSoftDeletionPreservesMemberships() throws Exception {
        access.grantMembership(102L, 103L, 101L, RESTAURANT_ADMIN);
        String operator = login("demo.cocina");
        String platform = login("demo.admin");
        String body = "{\"name\":\"Sede de prueba\",\"type\":\"Cocina de autor\"}";
        mvc.perform(post(CATALOG).header(HttpHeaders.AUTHORIZATION, operator)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden());
        mvc.perform(put(CATALOG + "/101/deactivation").header(HttpHeaders.AUTHORIZATION, operator))
                .andExpect(status().isForbidden());
        var creation = mvc.perform(post(CATALOG).header(HttpHeaders.AUTHORIZATION, platform)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.defaultCategoryId").isNotEmpty())
                .andReturn().getResponse().getContentAsString();
        String createdId = json.readTree(creation).get("restaurantId").asText();
        entities.flush();
        assertThat(jdbc.queryForObject("select count(*) from category where restaurant_id = ? and no_category",
                Integer.class, Long.valueOf(createdId))).isEqualTo(1);
        mvc.perform(put(CATALOG + "/999999999999/deactivation").header(HttpHeaders.AUTHORIZATION, platform))
                .andExpect(status().isNotFound());
        for (int attempt = 0; attempt < 2; attempt++) {
            mvc.perform(put(CATALOG + "/101/deactivation").header(HttpHeaders.AUTHORIZATION, platform))
                    .andExpect(status().isNoContent());
        }
        nearby("41001").andExpect(jsonPath("$[*].name", not(hasItem("Bruma de Luna"))));
        publication(operator, 101, "101", "PAUSED").andExpect(status().isForbidden());
        entities.flush();
        assertThat(jdbc.queryForObject("select restaurant_id from employee where id = 103", Long.class)).isEqualTo(101L);
        assertThat(jdbc.queryForObject("select count(*) from restaurant_membership where restaurant_id = 101", Integer.class))
                .isEqualTo(2);
        assertThat(jdbc.queryForList("select action from catalog_audit where actor_id = 102", String.class))
                .containsExactlyInAnyOrder("CREATED_RESTAURANT", "DEACTIVATED_RESTAURANT");
    }

    @Test
    void flushingAnOlderLegacyEditDoesNotOverwritePublicationOrDeactivation() {
        var food = entities.find(Food.class, 101L);
        var drink = entities.find(Drink.class, 115L);
        var restaurant = entities.find(Restaurant.class, 101L);
        jdbc.update("update product set menu_status = 'PAUSED' where id in (101, 115)");
        jdbc.update("update restaurant set active = false where id = 101");

        food.setName("Plato editado");
        drink.setName("Bebida editada");
        restaurant.setName("Sede editada");
        entities.flush();

        assertThat(jdbc.queryForList("select menu_status from product where id in (101, 115)", String.class))
                .containsExactly("PAUSED", "PAUSED");
        assertThat(jdbc.queryForObject("select active from restaurant where id = 101", Boolean.class)).isFalse();
    }

    private ResultActions publication(String bearer, long restaurantId, String productId, String state) throws Exception {
        return mvc.perform(put(CATALOG + "/{restaurantId}/products/{productId}/publication", restaurantId, productId)
                .header(HttpHeaders.AUTHORIZATION, bearer).contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"" + state + "\"}"));
    }

    private ResultActions nearby(String postalCode) throws Exception {
        return mvc.perform(get("/catalog/nearby").param("postalCode", postalCode)).andExpect(status().isOk());
    }

    private ResultActions publicMenu() throws Exception {
        return mvc.perform(get(CATALOG + "/101/menu").param("postalCode", "41001").param("search", "tortilla de prueba"))
                .andExpect(status().isOk());
    }

    private ResultActions quote(String customer, String productId) throws Exception {
        return mvc.perform(post("/orders/quote").header(HttpHeaders.AUTHORIZATION, customer)
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"restaurantId":101,"items":[{"productId":%s,"quantity":1}],
                         "deliveryAddress":{"street":"Calle de prueba 12","city":"Sevilla","postalCode":"41001"}}
                        """.formatted(productId)));
    }

    private String login(String username) throws Exception {
        var response = mvc.perform(post("/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(json.createObjectNode().put("username", username).put("password", "SoloDemo24!").toString()))
                .andExpect(status().isCreated()).andReturn().getResponse();
        return "Bearer " + json.readTree(response.getContentAsString()).get("token").asText();
    }
}
