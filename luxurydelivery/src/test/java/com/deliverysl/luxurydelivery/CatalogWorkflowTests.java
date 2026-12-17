package com.deliverysl.luxurydelivery;

import com.deliverysl.luxurydelivery.utils.DefaultsIds;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "jwt.secret=local-test-signing-key-not-for-runtime")
@AutoConfigureMockMvc
@Transactional
@WithMockUser(roles = "ADMIN")
class CatalogWorkflowTests {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper json;

    @Autowired
    private EntityManager entityManager;

    @ParameterizedTest
    @ValueSource(strings = {"/food", "/drink"})
    void replacesAllergensOnAnExistingProduct(String path) throws Exception {
        ObjectNode product = product(path, 2);
        product.putArray("allergensIdList").add(1).add(2);
        long id = idOf(create(path, product)
                .andExpect(jsonPath("$.allergenList[*].name", containsInAnyOrder("Lactosa", "Gluten"))));

        product.putArray("allergensIdList").add(3);
        mvc.perform(put(path + "/" + id).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsBytes(product)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.allergenList[*].name", containsInAnyOrder("Marisco")));
        entityManager.flush();
        entityManager.clear();
        mvc.perform(get("/product/{id}", id)).andExpect(status().isOk())
                .andExpect(jsonPath("$.allergenList[*].name", containsInAnyOrder("Marisco")));
    }

    @Test
    void createsCategoryAndMovesItsProductsToTheDefaultCategoryWhenItIsRetired() throws Exception {
        JsonNode category = json.readTree("""
                {"name":"Especialidades del día","description":"Platos de temporada","idRestaurant":1}
                """);
        long categoryId = idOf(create("/category", category));
        long productId = idOf(create("/food", product("/food", categoryId)));

        mvc.perform(put("/category/{id}", categoryId).contentType(MediaType.APPLICATION_JSON).content("""
                        {"name":"Especialidades del chef","description":"Platos de temporada","idRestaurant":1}
                        """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Especialidades del chef"));
        mvc.perform(get("/restaurant/1")).andExpect(status().isOk())
                .andExpect(jsonPath("$.categoryDTOList[*].name", hasItem("Especialidades del chef")));
        mvc.perform(delete("/category/{id}", categoryId)).andExpect(status().isNoContent());
        entityManager.flush();
        entityManager.clear();
        mvc.perform(get("/category/{id}", categoryId)).andExpect(status().isOk())
                .andExpect(jsonPath("$.activate").value(false));
        mvc.perform(get("/category/enable")).andExpect(status().isOk())
                .andExpect(jsonPath("$[*].name", not(hasItem("Especialidades del chef"))));
        mvc.perform(get("/product/{id}", productId)).andExpect(status().isOk())
                .andExpect(jsonPath("$.category").value("Sin categoría"))
                .andExpect(jsonPath("$.active").value(true));
    }

    @Test
    void reclassifiesRestaurantsWhenTheirTypeIsRetired() throws Exception {
        long type = idOf(create("/type", json.readTree("""
                {"name":"Cocina estacional","description":"Menús ligados al mercado"}
                """)));
        long restaurant = idOf(create("/restaurant", json.readTree("""
                {"name":"Mesa de temporada","rating":4.5,"avatar":"mesa.jpg","type":"Cocina estacional"}
                """)).andExpect(jsonPath("$.categoryDTOList[*].name", hasItem("Sin categoría"))));

        mvc.perform(get("/type")).andExpect(status().isOk())
                .andExpect(jsonPath("$[*].name", hasItem("Cocina estacional")));
        mvc.perform(put("/type/{id}", type).contentType(MediaType.APPLICATION_JSON).content("""
                        {"name":"Cocina de mercado","description":"Menús ligados al mercado"}
                        """))
                .andExpect(status().isOk()).andExpect(jsonPath("$.name").value("Cocina de mercado"));
        mvc.perform(get("/restaurant/{id}", restaurant)).andExpect(status().isOk())
                .andExpect(jsonPath("$.type").value("Cocina de mercado"));
        mvc.perform(delete("/admin/catalog/type/{id}", type)).andExpect(status().isConflict());
        mvc.perform(delete("/type/{id}", type)).andExpect(status().isNoContent());
        mvc.perform(get("/type/{id}", type)).andExpect(status().isOk())
                .andExpect(jsonPath("$.active").value(false));
        mvc.perform(get("/type/enable")).andExpect(status().isOk())
                .andExpect(jsonPath("$[*].name", not(hasItem("Cocina de mercado"))));
        mvc.perform(get("/restaurant/{id}", restaurant)).andExpect(status().isOk())
                .andExpect(jsonPath("$.type").value("Sin tipo"))
                .andExpect(jsonPath("$.active").value(true));
    }

    @Test
    void retiringARestaurantKeepsItsStaffInTheSystemRestaurant() throws Exception {
        mvc.perform(put("/restaurant/1").contentType(MediaType.APPLICATION_JSON).content("""
                        {"name":"Napoli de temporada","rating":4.5,"avatar":"napoli.jpg","type":"Italiano"}
                        """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rating").value(4.5));
        mvc.perform(get("/restaurant")).andExpect(status().isOk())
                .andExpect(jsonPath("$[*].name", hasItem("Napoli de temporada")));

        mvc.perform(delete("/restaurant/1")).andExpect(status().isOk());
        entityManager.flush();
        entityManager.clear();
        mvc.perform(get("/restaurant/1")).andExpect(status().isOk())
                .andExpect(jsonPath("$.active").value(false))
                .andExpect(jsonPath("$.employeeNumber").value(0));
        mvc.perform(get("/restaurant/{id}", DefaultsIds.DEFAULT_RESTAURANT_ID)).andExpect(status().isOk())
                .andExpect(jsonPath("$.employeeNumber").value(2));
        mvc.perform(get("/restaurant/enable")).andExpect(status().isOk())
                .andExpect(jsonPath("$[*].name", not(hasItem("Napoli de temporada"))));
    }

    @Test
    void canEditAnAllergenButCannotDeleteItWhileItIsUsedByADish() throws Exception {
        long allergen = idOf(create("/allergen", json.readTree("""
                {"name":"Mostaza","description":"Semillas de mostaza","image":"mostaza.png"}
                """)));
        var product = product("/food", 2);
        product.putArray("allergensIdList").add(allergen);
        long productId = idOf(create("/food", product));

        mvc.perform(put("/allergen/{id}", allergen).contentType(MediaType.APPLICATION_JSON).content("""
                        {"name":"Mostaza","description":"Mostaza y derivados","image":"mostaza.png"}
                        """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.description").value("Mostaza y derivados"));
        mvc.perform(delete("/admin/catalog/allergen/{id}", allergen)).andExpect(status().isConflict());
        mvc.perform(get("/allergen/{id}", allergen)).andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Mostaza"));
        mvc.perform(get("/allergen/enable")).andExpect(status().isOk())
                .andExpect(jsonPath("$[*].name", hasItem("Mostaza")));

        mvc.perform(delete("/product/{id}", productId)).andExpect(status().isNoContent());
        mvc.perform(get("/product/enable")).andExpect(status().isOk())
                .andExpect(jsonPath("$[*].name", not(hasItem("Arroz de temporada"))));
        mvc.perform(delete("/allergen/{id}", allergen)).andExpect(status().isNoContent());
        mvc.perform(get("/allergen/enable")).andExpect(status().isOk())
                .andExpect(jsonPath("$[*].name", not(hasItem("Mostaza"))));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            category/2   | {"name":"Para compartir","description":"Pequeños platos"}                             | $.description | Pequeños platos
            allergen/1   | {"name":"Lactosa","description":"Leche y derivados","image":"leche.png"}               | $.image       | leche.png
            restaurant/1 | {"name":"La bella Napoli","location":"Mairena","phone":"954000000","rating":4.5}       | $.phone       | 954000000
            type/2       | {"name":"Italiano","description":"Cocina tradicional italiana"}                        | $.description | Cocina tradicional italiana
            drink/4      | {"name":"Chianti Classico","price":6.50,"drinkSize":"SMALL","alcoholic":true}           | $.drinkSize   | SMALL
            """)
    void savesTheEditableFieldsOfEachCatalogSection(String entry, String update, String field, String expected) throws Exception {
        String path = "/admin/catalog/" + entry;
        mvc.perform(put(path).contentType(MediaType.APPLICATION_JSON).content(update))
                .andExpect(status().isNoContent());
        mvc.perform(get(path)).andExpect(status().isOk()).andExpect(jsonPath(field).value(expected));
    }

    @ParameterizedTest
    @CsvSource({
            "restaurant, restaurant.not-found",
            "type, type.not-found",
            "category, Category.not-found",
            "product, product.not-found",
            "allergen, Allergen.not-found"
    })
    void missingCatalogItemsReturnTheResourceError(String resource, String code) throws Exception {
        mvc.perform(get("/{resource}/9999", resource)).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(code));
    }

    private ObjectNode product(String path, long categoryId) {
        var product = json.createObjectNode()
                .put("name", path.equals("/food") ? "Arroz de temporada" : "Mosto de temporada")
                .put("description", "Elaboración artesanal")
                .put("image", "temporada.jpg")
                .put("price", 14.50)
                .put("categoryId", categoryId);
        product.putArray("allergensIdList");
        if (path.equals("/food")) {
            return product.put("calories", 450).put("foodPortion", "FULL");
        }
        return product.put("drinkSize", "MEDIUM").put("alcoholic", false);
    }

    private ResultActions create(String path, JsonNode body) throws Exception {
        return mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(body))).andExpect(status().isCreated());
    }

    private long idOf(ResultActions result) throws Exception {
        var response = result.andExpect(jsonPath("$.id").isNumber()).andReturn().getResponse();
        return json.readTree(response.getContentAsString()).get("id").asLong();
    }
}
