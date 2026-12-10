package com.wms;

import static org.hamcrest.Matchers.hasItem;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

@IntegrationTest
class ApiSmokeTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    JdbcTemplate jdbc;

    String token;

    @BeforeEach
    void login() throws Exception {
        String body = mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"admin\",\"password\":\"admin-test-pass\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.roles", hasItem("ADMIN")))
                .andExpect(jsonPath("$.user.permissions.length()").value(32))
                .andReturn().getResponse().getContentAsString();
        token = json.readTree(body).get("accessToken").asText();
    }

    @Test
    void wrongPasswordIsLocalized() throws Exception {
        String bad = "{\"username\":\"admin\",\"password\":\"nope\"}";
        mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON).content(bad))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"))
                .andExpect(jsonPath("$.detail").value("Tên đăng nhập hoặc mật khẩu không đúng."));
        mvc.perform(post("/api/v1/auth/login").header("Accept-Language", "en-US")
                        .contentType(MediaType.APPLICATION_JSON).content(bad))
                .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"))
                .andExpect(jsonPath("$.detail").value("Incorrect username or password."));
    }

    @Test
    void requestsWithoutTokenGet401ProblemDetail() throws Exception {
        mvc.perform(get("/api/v1/products").header("Accept-Language", "en"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"))
                .andExpect(jsonPath("$.title").value("Not signed in"));
    }

    @Test
    void productCrudAndValidation() throws Exception {
        Long uomId = jdbc.queryForObject(
                "insert into uoms (code, name) values ('PCS-T', 'Cái') returning id", Long.class);
        String create = """
                {"sku":"SP-T01","name":"Sữa hộp 180ml","baseUomId":%d,"barcode":"8930001","trackLot":true}
                """.formatted(uomId);
        mvc.perform(post("/api/v1/products").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(create))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.sku").value("SP-T01"))
                .andExpect(jsonPath("$.isActive").value(true));

        mvc.perform(get("/api/v1/products").param("q", "sữa").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1));

        // Same SKU again -> stable code, localized detail
        mvc.perform(post("/api/v1/products").header("Authorization", "Bearer " + token)
                        .header("Accept-Language", "en").contentType(MediaType.APPLICATION_JSON).content(create))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DUPLICATE_CODE"))
                .andExpect(jsonPath("$.detail").value("Code SP-T01 is already in use."));

        // Field validation messages follow the language
        mvc.perform(post("/api/v1/products").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"sku\":\"\",\"name\":\"x\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.errors[?(@.field=='sku')].message").value("Không được để trống"));

        mvc.perform(get("/api/v1/products/999999").header("Authorization", "Bearer " + token)
                        .header("Accept-Language", "en"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.detail").value("Product with id 999,999 was not found."));
    }

    @Test
    void enumLabelsFollowLanguage() throws Exception {
        mvc.perform(get("/api/v1/lookups/enums").header("Authorization", "Bearer " + token))
                .andExpect(jsonPath("$.OutboundOrderStatus[0].value").value("DRAFT"))
                .andExpect(jsonPath("$.OutboundOrderStatus[0].label").value("Nháp"));
        mvc.perform(get("/api/v1/lookups/enums").header("Authorization", "Bearer " + token)
                        .header("Accept-Language", "en"))
                .andExpect(jsonPath("$.StockStatus[1].label").value("QC pending"));
    }

    @Test
    void preferencesStoreLocale() throws Exception {
        mvc.perform(put("/api/v1/auth/me/preferences").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"locale\":\"en-GB\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.locale").value("en"));
        mvc.perform(put("/api/v1/auth/me/preferences").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"locale\":\"fr\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("UNSUPPORTED_LOCALE"));
        JsonNode me = json.readTree(mvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + token))
                .andReturn().getResponse().getContentAsString());
        org.junit.jupiter.api.Assertions.assertEquals("en", me.get("locale").asText());
        // Leave the shared admin as it was for other tests
        jdbc.update("update users set locale = 'vi' where username = 'admin'");
    }
}
