package com.deliverysl.luxurydelivery;

import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@ActiveProfiles("demo")
@SpringBootTest(properties = {
        "jwt.secret=local-test-signing-key-not-for-runtime",
        "app.auth.cookie-secure=true"
})
@AutoConfigureMockMvc
class BrowserSessionTests {

    private static final String SESSION = "/auth/session";
    private static final String FRONTEND = "http://localhost:4200";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JsonMapper json;

    @Test
    void doesNotExposeOrderUpdatesByDefault() throws Exception {
        mvc.perform(get(SESSION + "/order-updates/101").header("Sec-Fetch-Site", "same-origin"))
                .andExpect(status().isNotFound());
    }

    @Test
    void startsRestoresAndRevokesAdministratorSession() throws Exception {
        var login = mvc.perform(post(SESSION + "/login")
                        .header(HttpHeaders.ORIGIN, FRONTEND)
                        .header("X-Session-Request", "1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"demo.admin","password":"SoloDemo24!"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.profile.roles[0]").value("ADMIN"))
                .andExpect(jsonPath("$.refreshToken").doesNotExist())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS, "true"))
                .andExpect(header().string(HttpHeaders.SET_COOKIE, allOf(
                        containsString("HttpOnly"), containsString("Secure"), containsString("SameSite=Strict"))))
                .andReturn().getResponse();
        Cookie cookie = login.getCookie("luxury_session");
        String access = json.readTree(login.getContentAsString()).get("accessToken").asText();

        mvc.perform(get("/admin/catalog/product/101").header(HttpHeaders.AUTHORIZATION, "Bearer " + access))
                .andExpect(status().isOk());
        mvc.perform(post(SESSION + "/refresh").header("X-Session-Request", "1").cookie(cookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.profile.username").value("demo.admin"));
        mvc.perform(post(SESSION + "/logout").header("X-Session-Request", "1").cookie(cookie))
                .andExpect(status().isNoContent())
                .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("Max-Age=0")));
        mvc.perform(get("/admin/catalog/product/101").header(HttpHeaders.AUTHORIZATION, "Bearer " + access))
                .andExpect(status().isUnauthorized());
        mvc.perform(post(SESSION + "/refresh").header("X-Session-Request", "1").cookie(cookie))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void oidcRoutesAreAbsentByDefault() throws Exception {
        mvc.perform(get(SESSION + "/oauth2/authorization/keycloak")).andExpect(status().isNotFound());
        mvc.perform(get("/api/login/oauth2/code/keycloak")).andExpect(status().isUnauthorized());
    }

    @Test
    void rejectsUntrustedOriginsAndInvalidCredentials() throws Exception {
        mvc.perform(options(SESSION + "/login")
                        .header(HttpHeaders.ORIGIN, "http://untrusted.example")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "content-type,x-session-request"))
                .andExpect(status().isForbidden());

        mvc.perform(post(SESSION + "/login").header("X-Session-Request", "1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"demo.admin","password":"incorrecta"}
                                """))
                .andExpect(status().isUnauthorized())
                .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));
    }

    @Test
    void clientSessionCannotManageTheCatalog() throws Exception {
        var login = mvc.perform(post(SESSION + "/login").header("X-Session-Request", "1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"demo.catalogo","password":"SoloDemo24!"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.profile.roles[0]").value("CLIENT"))
                .andReturn().getResponse();
        String bearer = "Bearer " + json.readTree(login.getContentAsString()).get("accessToken").asText();

        mvc.perform(get("/admin/catalog/product/101").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isForbidden());
        mvc.perform(delete("/product/101").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isForbidden());
        mvc.perform(get("/usuario").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isForbidden());
        mvc.perform(get("/product").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk());
    }

    @Test
    void customerLoginRejectsStaffAndAllowsTheCustomerAppOrigin() throws Exception {
        String path = SESSION + "/customer/login";
        String origin = "http://localhost:4300";
        var staff = login("demo.admin");
        mvc.perform(post(path).header(HttpHeaders.ORIGIN, origin).header("X-Session-Request", "1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"demo.admin","password":"SoloDemo24!"}
                                """))
                .andExpect(status().isUnauthorized())
                .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));
        mvc.perform(get("/admin/catalog/product/101").header(HttpHeaders.AUTHORIZATION, bearer(staff)))
                .andExpect(status().isOk());
        mvc.perform(post(path).header(HttpHeaders.ORIGIN, origin).header("X-Session-Request", "1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"demo.catalogo","password":"SoloDemo24!"}
                                """))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, origin))
                .andExpect(jsonPath("$.profile.roles[0]").value("CLIENT"));
    }

    @Test
    void aNewBrowserLoginReplacesThePreviousSession() throws Exception {
        var oldSession = login("demo.catalogo");
        var newSession = login("demo.catalogo");

        mvc.perform(get("/product").header(HttpHeaders.AUTHORIZATION, bearer(oldSession)))
                .andExpect(status().isUnauthorized());
        mvc.perform(post(SESSION + "/refresh").header("X-Session-Request", "1")
                        .cookie(oldSession.getCookie("luxury_session")))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/product").header(HttpHeaders.AUTHORIZATION, bearer(newSession)))
                .andExpect(status().isOk());
    }

    @Test
    @Transactional
    void anAccountDeactivatedByAdministrationCannotUseOrRestoreItsSession() throws Exception {
        var customer = login("demo.otrocliente");
        String admin = bearer(login("demo.admin"));
        mvc.perform(get("/usuario").header(HttpHeaders.AUTHORIZATION, admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$[*].id", hasItem(107)));
        mvc.perform(delete("/usuario/107").header(HttpHeaders.AUTHORIZATION, admin))
                .andExpect(status().isNoContent());
        mvc.perform(get("/usuario/107").header(HttpHeaders.AUTHORIZATION, admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$.active").value(false));
        mvc.perform(get("/usuario/enable").header(HttpHeaders.AUTHORIZATION, admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$[*].id", not(hasItem(107))));
        mvc.perform(get("/product").header(HttpHeaders.AUTHORIZATION, bearer(customer)))
                .andExpect(status().isUnauthorized());
        mvc.perform(post(SESSION + "/refresh").header("X-Session-Request", "1")
                        .cookie(customer.getCookie("luxury_session")))
                .andExpect(status().isUnauthorized());
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"username\":\"demo.catalogo\"}", "{"})
    void invalidBrowserLoginRequestsDoNotCreateASession(String credentials) throws Exception {
        mvc.perform(post(SESSION + "/login").header("X-Session-Request", "1")
                        .contentType(MediaType.APPLICATION_JSON).content(credentials))
                .andExpect(status().isBadRequest())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));
    }

    @Test
    void rotatesTheRefreshTokenForTheNativeJwtSession() throws Exception {
        var login = mvc.perform(post("/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"demo.catalogo","password":"SoloDemo24!"}
                                """))
                .andExpect(status().isCreated())
                .andReturn().getResponse();
        String originalToken = json.readTree(login.getContentAsString()).get("refreshToken").asText();
        var refresh = mvc.perform(post("/auth/refresh-token").contentType(MediaType.APPLICATION_JSON)
                        .content(json.createObjectNode().put("refreshToken", originalToken).toString()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.refreshToken").isNotEmpty())
                .andReturn().getResponse();
        var updatedSession = json.readTree(refresh.getContentAsString());
        assertNotEquals(originalToken, updatedSession.get("refreshToken").asText());
        mvc.perform(get("/product").header(HttpHeaders.AUTHORIZATION, "Bearer " + updatedSession.get("token").asText()))
                .andExpect(status().isOk());
    }

    private MockHttpServletResponse login(String username) throws Exception {
        return mvc.perform(post(SESSION + "/login").header("X-Session-Request", "1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.createObjectNode().put("username", username).put("password", "SoloDemo24!").toString()))
                .andExpect(status().isOk())
                .andReturn().getResponse();
    }

    private String bearer(MockHttpServletResponse session) throws Exception {
        return "Bearer " + json.readTree(session.getContentAsString()).get("accessToken").asText();
    }
}
