package com.deliverysl.luxurydelivery;

import com.deliverysl.luxurydelivery.security.jwt.access.JwtProvider;
import com.deliverysl.luxurydelivery.user.repository.UserRepository;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.matchesPattern;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@ActiveProfiles("demo")
@SpringBootTest(properties = {
        "jwt.secret=local-test-signing-key-not-for-runtime",
        "spring.jpa.show-sql=false",
        "spring.jpa.properties.hibernate.generate_statistics=true",
        "spring.jpa.properties.hibernate.query.fail_on_pagination_over_collection_fetch=true"
})
@AutoConfigureMockMvc
class PublicCatalogTests {
    private static final String RESTAURANTS = "/api/v1/catalog/restaurants";
    private static final String MENU = RESTAURANTS + "/{restaurantId}/menu";

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private EntityManagerFactory entities;
    @Autowired private JwtProvider tokens;
    @Autowired private UserRepository users;

    @Test
    void listsAnonymousPagesWithFiltersAndLiteralSearch() throws Exception {
        mvc.perform(get(RESTAURANTS).param("postalCode", "41001").param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.coverageMode").value("APPROXIMATE_POSTAL_CODE"))
                .andExpect(jsonPath("$.currency").value("EUR"))
                .andExpect(jsonPath("$.items[*].restaurantId", contains("101", "105")))
                .andExpect(jsonPath("$.items[0].deliveryStatus").value("OPEN"))
                .andExpect(jsonPath("$.items[0].deliveryFeeMinor").value(450))
                .andExpect(jsonPath("$.items[0].menu").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.items[0].phone").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.items[0].pickupAddress").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.items[0].employeeList").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(2))
                .andExpect(jsonPath("$.hasNext").value(true));
        mvc.perform(get(RESTAURANTS).param("postalCode", "41001").param("size", "2").param("page", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].restaurantId", contains("104")))
                .andExpect(jsonPath("$.hasNext").value(false));
        mvc.perform(get(RESTAURANTS).param("postalCode", "41001").param("typeId", "105").param("search", "  TRiAnA  "))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].restaurantId", contains("105")))
                .andExpect(jsonPath("$.items[0].cuisine").value("Pizza napolitana"));
        mvc.perform(get(RESTAURANTS).param("postalCode", "41001").param("search", "%"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.emptyState.code").value("NO_FILTER_RESULTS"));
    }

    @Test
    @Transactional
    void distinguishesOutsidePostalCodeClosedPausedAndMissingMenus() throws Exception {
        jdbc.update("update restaurant set delivery_accepting_orders = false where id = 101");
        jdbc.update("update restaurant set delivery_opens_at = null where id = 105");
        jdbc.update("update restaurant set active = false where id = 104");
        jdbc.update("update restaurant set delivery_postal_code = '41001' where id = 999999999999");
        jdbc.update("update product set menu_status = 'DRAFT' where category_id = 109");

        mvc.perform(get(RESTAURANTS).param("postalCode", "41001"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].restaurantId", contains("101", "105", "106")))
                .andExpect(jsonPath("$.items[*].deliveryStatus", contains("PAUSED", "CLOSED", "OPEN")))
                .andExpect(jsonPath("$.items[0].deliveryFeeMinor").isEmpty())
                .andExpect(jsonPath("$.items[1].leadMinutes").isEmpty());
        mvc.perform(get(RESTAURANTS).param("postalCode", "28001").param("typeId", "101"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty())
                .andExpect(jsonPath("$.emptyState.code").value("NO_POSTAL_RESULTS"))
                .andExpect(jsonPath("$.emptyState.message").isNotEmpty());
        mvc.perform(get(RESTAURANTS).param("postalCode", "41001").param("page", "100"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.emptyState.code").value("PAGE_OUT_OF_RANGE"));
        mvc.perform(get(MENU, 101).param("postalCode", "41001"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.restaurant.deliveryStatus").value("PAUSED"))
                .andExpect(jsonPath("$.items").isNotEmpty());
        mvc.perform(get(MENU, 107).param("postalCode", "41001"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.emptyState.code").value("EMPTY_MENU"));
        for (long hidden : new long[]{102, 104, 999999999999L, 9999}) {
            mvc.perform(get(MENU, hidden).param("postalCode", "41001"))
                    .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("catalog.not-found"));
        }
    }

    @Test
    @Transactional
    void filtersBeforePagingAndDoesNotReadProductsFromOtherRestaurants() throws Exception {
        jdbc.update("update product set menu_status = 'DRAFT' where id = 102");
        jdbc.update("update product set menu_status = 'PAUSED' where id = 103");
        jdbc.update("update product set menu_status = 'SOLD_OUT' where id = 115");
        jdbc.update("update product set active = false where id = 116");
        jdbc.update("update product set price = -1 where id = 117");
        jdbc.update("update category set active = false where id = 105");

        mvc.perform(get(MENU, 101).param("postalCode", "41001").param("size", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[*].productId", contains("101")))
                .andExpect(jsonPath("$.items[0].priceMinor").value(2450))
                .andExpect(jsonPath("$.items[0].categoryId").value("101"))
                .andExpect(jsonPath("$.items[0].allergens").isNotEmpty())
                .andExpect(jsonPath("$.items[0].menuStatus").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.hasNext").value(false));
        mvc.perform(get(MENU, 101).param("postalCode", "41001").param("categoryId", "101").param("search", "RROZ"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[*].productId", contains("101")));
        mvc.perform(get(MENU, 101).param("postalCode", "41001").param("categoryId", "102"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty())
                .andExpect(jsonPath("$.emptyState.code").value("NO_FILTER_RESULTS"));
    }

    @Test
    void sendsV1ProblemsForUnsupportedInputsAndOnlyGrantsExactPublicReads() throws Exception {
        for (String parameter : new String[]{"addressId", "latitude", "longitude", "postalCode"}) {
            mvc.perform(get(RESTAURANTS).param("postalCode", "41001").param(parameter, "1"))
                    .andExpect(status().isBadRequest())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                    .andExpect(jsonPath("$.traceId", matchesPattern("[0-9a-f]{32}")))
                    .andExpect(jsonPath("$.code").value("request.validation-error"));
        }
        mvc.perform(get(MENU, 101).param("postalCode", "41001").param("addressId", "00000000-0000-4000-8000-000000000001"))
                .andExpect(status().isBadRequest());
        mvc.perform(get(MENU, 101).param("postalCode", "41001").param("addressId", ""))
                .andExpect(status().isBadRequest());
        mvc.perform(get(MENU, 101)).andExpect(status().isBadRequest());
        mvc.perform(get(RESTAURANTS)).andExpect(status().isBadRequest());
        mvc.perform(get(RESTAURANTS).param("postalCode", "4100A")).andExpect(status().isBadRequest());
        mvc.perform(get(MENU, 101).param("postalCode", "41001").param("size", "101")).andExpect(status().isBadRequest());
        mvc.perform(get(MENU, 101).param("postalCode", "41001").param("page", "1000001")).andExpect(status().isBadRequest());
        mvc.perform(get(MENU, 101).param("postalCode", "41001").param("size", "texto")).andExpect(status().isBadRequest());
        mvc.perform(get(MENU, 101).param("postalCode", "41001").param("search", "a".repeat(101)))
                .andExpect(status().isBadRequest());
        mvc.perform(get(MENU, "9999999999999999999").param("postalCode", "41001")).andExpect(status().isBadRequest());
        mvc.perform(get(MENU, "0x65").param("postalCode", "41001")).andExpect(status().isBadRequest());
        mvc.perform(get(RESTAURANTS).param("postalCode", "41001").header(HttpHeaders.AUTHORIZATION, "Bearer invalid"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("auth.session-required"));
        mvc.perform(get(RESTAURANTS + "/101/products")).andExpect(status().isUnauthorized());
        mvc.perform(post(RESTAURANTS + "/101/dishes")).andExpect(status().isUnauthorized());
        mvc.perform(put(RESTAURANTS + "/101/products/101/publication")).andExpect(status().isUnauthorized());
        mvc.perform(post(RESTAURANTS)).andExpect(status().isUnauthorized());
        mvc.perform(put(RESTAURANTS + "/101/deactivation")).andExpect(status().isUnauthorized());
        mvc.perform(post(MENU, 101)).andExpect(status().isUnauthorized());
    }

    @Test
    void requiresACustomerForPreciseModeAndDoesNotFallBackWhenVerificationIsUnavailable() throws Exception {
        String customer = "Bearer " + tokens.generateToken(users.findById(101L).orElseThrow());
        mvc.perform(get(MENU, 101).param("addressId", "00000000-0000-4000-8000-000000000001"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("auth.session-required"));
        mvc.perform(get(MENU, 101).param("addressId", "1-1-1-1-1").header(HttpHeaders.AUTHORIZATION, customer))
                .andExpect(status().isBadRequest());
        mvc.perform(get(MENU, 101).param("addressId", "00000000-0000-4000-8000-000000000001")
                        .header(HttpHeaders.AUTHORIZATION, customer))
                .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("catalog.request-failed"))
                .andExpect(jsonPath("$.items").doesNotHaveJsonPath());
        mvc.perform(get(RESTAURANTS).param("addressId", "00000000-0000-4000-8000-000000000001")
                        .header(HttpHeaders.AUTHORIZATION, customer))
                .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("catalog.request-failed"))
                .andExpect(jsonPath("$.items").doesNotHaveJsonPath());
        mvc.perform(get(MENU, 101).param("postalCode", "41001"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.coverageMode").value("APPROXIMATE_POSTAL_CODE"))
                .andExpect(jsonPath("$.items").isNotEmpty());
    }

    @Test
    void hasConstantQueryCountAcrossDifferentPageSizes() throws Exception {
        var stats = entities.unwrap(SessionFactory.class).getStatistics();
        for (String size : new String[]{"1", "100"}) {
            stats.clear();
            mvc.perform(get(RESTAURANTS).param("postalCode", "41001").param("size", size)).andExpect(status().isOk());
            assertThat(stats.getPrepareStatementCount()).isEqualTo(1);

            stats.clear();
            mvc.perform(get(MENU, 101).param("postalCode", "41001").param("size", size))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.items", hasSize("1".equals(size) ? 1 : 7)))
                    .andExpect(jsonPath("$.hasNext").value("1".equals(size)));
            assertThat(stats.getPrepareStatementCount()).isEqualTo(3);
        }
    }
}
