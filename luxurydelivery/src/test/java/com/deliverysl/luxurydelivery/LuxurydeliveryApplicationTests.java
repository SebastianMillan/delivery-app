package com.deliverysl.luxurydelivery;

import com.deliverysl.luxurydelivery.user.model.Client;
import com.deliverysl.luxurydelivery.user.model.UserRole;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.util.Set;

import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "jwt.secret=local-test-signing-key-not-for-runtime")
@AutoConfigureMockMvc
class LuxurydeliveryApplicationTests {

	@Autowired
	private MockMvc mvc;

	@Test
	void contextLoads() {
	}

	@Test
	@WithMockUser(roles = "ADMIN")
	void actuatorIsDisabledByDefault() throws Exception {
		mvc.perform(get("/actuator/prometheus")).andExpect(status().isNotFound());
		mvc.perform(get("/actuator/health")).andExpect(status().isNotFound());
	}

	@Test
	@WithMockUser
	void listsFoodAndDrinksFromTheCatalog() throws Exception {
		mvc.perform(get("/food"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$[*].name", hasItem("Pizza Margherita")));

		mvc.perform(get("/drink"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$[*].name", hasItem("Chianti Classico")));
	}

	@Test
	@Transactional
	@WithMockUser(roles = "ADMIN")
	void editsDeactivatesAndDeletesCatalogRecords() throws Exception {
		mvc.perform(get("/admin/catalog/food/1"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.calories").value(850));

		mvc.perform(put("/admin/catalog/food/1")
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"name":"Pizza de la casa","price":16.50,"calories":750}
								"""))
				.andExpect(status().isNoContent());

		for (int attempt = 0; attempt < 2; attempt++) {
			mvc.perform(put("/admin/catalog/food/1/deactivate"))
					.andExpect(status().isNoContent());
		}

		mvc.perform(get("/product/1"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.name").value("Pizza de la casa"))
				.andExpect(jsonPath("$.active").value(false));

		mvc.perform(delete("/admin/catalog/allergen/3")).andExpect(status().isNoContent());
		mvc.perform(get("/allergen"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$[*].name", not(hasItem("Marisco"))));
	}

	@Test
	@WithMockUser(roles = "ADMIN")
	void preventsDeletingReferencedAndSystemRecords() throws Exception {
		mvc.perform(delete("/admin/catalog/product/1"))
				.andExpect(status().isConflict());
		mvc.perform(delete("/admin/catalog/category/3"))
				.andExpect(status().isConflict());
		mvc.perform(delete("/admin/catalog/restaurant/1"))
				.andExpect(status().isConflict());
		mvc.perform(delete("/admin/catalog/type/999999999999"))
				.andExpect(status().isForbidden());
	}

	@Test
	@WithMockUser(roles = "CLIENT")
	void deniesCatalogWritesToClients() throws Exception {
		mvc.perform(put("/admin/catalog/food/1/deactivate"))
				.andExpect(status().isForbidden());
		mvc.perform(delete("/admin/catalog/allergen/3"))
				.andExpect(status().isForbidden());
	}

	@Test
	void rejectsCheckoutWhenSimulatedPaymentsAreDisabled() throws Exception {
		Client customer = Client.builder().id(5L).username("paco.lopez").roles(Set.of(UserRole.CLIENT)).build();
		mvc.perform(post("/orders").with(user(customer)).contentType(MediaType.APPLICATION_JSON)
						.content("""
								{
								  "requestId": "c0b36142-33bd-412d-8a56-9cf199d53030",
								  "quoteKey": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
								  "cart": {
								    "restaurantId": 1,
								    "items": [{"productId": 1, "quantity": 1}],
								    "deliveryAddress": {"street": "Calle de prueba 1", "city": "Sevilla", "postalCode": "41001"}
								  }
								}
								"""))
				.andExpect(status().isServiceUnavailable())
				.andExpect(jsonPath("$.code").value("order.payment-unavailable"));
	}

}
