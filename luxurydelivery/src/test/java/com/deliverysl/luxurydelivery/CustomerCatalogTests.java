package com.deliverysl.luxurydelivery;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ActiveProfiles("demo")
@SpringBootTest(properties = {
        "jwt.secret=local-test-signing-key-not-for-runtime",
        "app.auth.cookie-secure=true"
})
@AutoConfigureMockMvc
class CustomerCatalogTests {
    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void showsTheLocalCatalogWithoutExposingPrivateFieldsOrOpeningOrders() throws Exception {
        mvc.perform(get("/catalog/nearby").param("postalCode", "41001"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].name", contains(
                        "Bruma de Luna", "Forno de Triana", "Koi del Sur", "Raíz y Huerta", "Taller de Almendra")))
                .andExpect(jsonPath("$[0].image").value("demo-covers/bruma.webp"))
                .andExpect(jsonPath("$[0].open").value(true))
                .andExpect(jsonPath("$[0].deliveryFee").value(4.50))
                .andExpect(jsonPath("$[0].menu[?(@.name == 'Arroz meloso de setas')].price", contains(24.50)))
                .andExpect(jsonPath("$[0].menu[?(@.name == 'Arroz meloso de setas')].allergens[0]").isNotEmpty())
                .andExpect(jsonPath("$[0].pickupAddress").doesNotHaveJsonPath())
                .andExpect(jsonPath("$[0].phone").doesNotHaveJsonPath());
        mvc.perform(get("/catalog/nearby").param("postalCode", "11001"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].name", contains("Marea de Sal")))
                .andExpect(jsonPath("$[0].menu", hasSize(4)));
        mvc.perform(post("/catalog/nearby")).andExpect(status().isUnauthorized());
        mvc.perform(get("/restaurant")).andExpect(status().isUnauthorized());
        mvc.perform(post("/orders/quote")).andExpect(status().isUnauthorized());
        mvc.perform(post("/orders")).andExpect(status().isUnauthorized());
    }

    @Test
    void handlesAbsentInvalidAndUncoveredPostalCodes() throws Exception {
        mvc.perform(get("/catalog/nearby")).andExpect(status().isBadRequest());
        mvc.perform(get("/catalog/nearby").param("postalCode", "4100A")).andExpect(status().isBadRequest());
        mvc.perform(get("/catalog/nearby").param("postalCode", "28001"))
                .andExpect(status().isOk()).andExpect(jsonPath("$").isEmpty());
    }

    @Test
    @Transactional
    void hidesInactiveCatalogEntriesAndStillShowsTheMenuOfAPausedRestaurant() throws Exception {
        jdbc.update("update restaurant set active = false where id = 104");
        jdbc.update("update restaurant set delivery_accepting_orders = false where id = 101");
        jdbc.update("update category set active = false where id = 105");
        jdbc.update("update product set active = false where id = 102");
        jdbc.update("update product set price = -1 where id = 103");

        mvc.perform(get("/catalog/nearby").param("postalCode", "41001"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].name", not(hasItem("Taller de Almendra"))))
                .andExpect(jsonPath("$[?(@.id == 101)].open", contains(false)))
                .andExpect(jsonPath("$[?(@.id == 101)].menu[*].name", contains("Arroz meloso de setas")));
    }
}
