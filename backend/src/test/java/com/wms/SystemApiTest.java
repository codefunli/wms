package com.wms;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** Users, roles, sessions, lockout, settings and audit log (SYS-01 … SYS-04). */
@IntegrationTest
class SystemApiTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    JdbcTemplate jdbc;

    TestData data;
    String admin;
    String n;
    long wh;

    @BeforeEach
    void setUp() throws Exception {
        data = new TestData(jdbc);
        admin = token(login("admin", "admin-test-pass").andExpect(status().isOk()));
        n = data.tag.toLowerCase();
        wh = data.warehouse();
    }

    @Test
    void userLifecycleWithTemporaryPasswordLockAndReset() throws Exception {
        long picker = roleId("PICKER");
        JsonNode created = body(as(admin, post("/api/v1/users"), form("u" + n, List.of(picker), List.of(wh), null))
                .andExpect(status().isCreated()));
        long id = created.at("/user/id").asLong();
        String temp = created.get("temporaryPassword").asText();
        assertThat(temp).hasSizeGreaterThanOrEqualTo(10);
        assertThat(created.at("/user/mustChangePassword").asBoolean()).isTrue();
        assertThat(created.at("/user/roles/0/code").asText()).isEqualTo("PICKER");
        as(admin, post("/api/v1/users"), form("U" + n, List.of(), List.of(), null)).andExpect(status().isConflict()); // name taken, any case

        // First login must change the temporary password; weak or wrong passwords are refused
        JsonNode first = body(login("u" + n, temp).andExpect(status().isOk()));
        assertThat(first.at("/user/mustChangePassword").asBoolean()).isTrue();
        String t1 = first.get("accessToken").asText();
        as(t1, put("/api/v1/auth/me/password"), Map.of("currentPassword", temp, "newPassword", "short1"))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("WEAK_PASSWORD"));
        as(t1, put("/api/v1/auth/me/password"), Map.of("currentPassword", "nope", "newPassword", "Kho2026moi"))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("WRONG_PASSWORD"));
        String t2 = token(as(t1, put("/api/v1/auth/me/password"), Map.of("currentPassword", temp, "newPassword", "Kho2026moi"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.user.mustChangePassword").value(false)));
        // The old session ended, the new one works
        as(t1, get("/api/v1/auth/me"), null).andExpect(status().isUnauthorized());
        as(t2, get("/api/v1/auth/me"), null).andExpect(status().isOk());

        // Lock ends the session and blocks login; unlock lets the user in again
        long version = body(as(admin, get("/api/v1/users/" + id), null)).get("version").asLong();
        as(admin, post("/api/v1/users/" + id + "/lock"), Map.of("version", version))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("LOCKED"));
        as(t2, get("/api/v1/auth/me"), null).andExpect(status().isUnauthorized());
        login("u" + n, "Kho2026moi").andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCOUNT_LOCKED"));
        as(admin, post("/api/v1/users/" + id + "/unlock"), null).andExpect(status().isOk());
        String t3 = token(login("u" + n, "Kho2026moi").andExpect(status().isOk()));

        // Reset gives a new temporary password and ends the session again
        JsonNode reset = body(as(admin, post("/api/v1/users/" + id + "/reset-password"), null).andExpect(status().isOk()));
        as(t3, get("/api/v1/auth/me"), null).andExpect(status().isUnauthorized());
        login("u" + n, "Kho2026moi").andExpect(status().isUnauthorized());
        login("u" + n, reset.get("temporaryPassword").asText()).andExpect(status().isOk())
                .andExpect(jsonPath("$.user.mustChangePassword").value(true));

        // Each step is in the audit log, without passwords
        JsonNode log = body(as(admin, get("/api/v1/audit-logs?entityType=USER&entityId=" + id), null).andExpect(status().isOk()));
        List<String> actions = log.get("content").findValuesAsText("action");
        assertThat(actions).contains("CREATE", "PASSWORD_CHANGE", "LOCK", "UNLOCK", "PASSWORD_RESET", "LOGIN");
        assertThat(log.toString()).doesNotContain(temp).doesNotContain("Kho2026moi");
    }

    @Test
    void wrongPasswordsLockTheAccount() throws Exception {
        JsonNode created = body(as(admin, post("/api/v1/users"), form("w" + n, List.of(), List.of(), null)).andExpect(status().isCreated()));
        long id = created.at("/user/id").asLong();
        for (int i = 1; i < 5; i++) {
            login("w" + n, "wrong" + i).andExpect(status().isUnauthorized());
        }
        login("w" + n, "wrong5").andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCOUNT_LOCKED"));
        login("w" + n, created.get("temporaryPassword").asText()).andExpect(status().isForbidden());
        as(admin, get("/api/v1/users/" + id), null).andExpect(jsonPath("$.status").value("LOCKED"))
                .andExpect(jsonPath("$.failedLoginCount").value(5));
        JsonNode log = body(as(admin, get("/api/v1/audit-logs?action=ACCOUNT_LOCKED&entityId=" + id), null));
        assertThat(log.get("totalElements").asLong()).isEqualTo(1);
        assertThat(log.at("/content/0/actionLabel").asText()).isEqualTo("Tự khóa do sai mật khẩu");
    }

    @Test
    void managersCannotHandOutMoreThanTheyHold() throws Exception {
        // A role with user and role management only
        JsonNode role = body(as(admin, post("/api/v1/roles"), Map.of("code", "HR_" + n.toUpperCase(), "name", "Nhân sự " + n,
                "permissions", List.of("USER_MANAGE", "ROLE_MANAGE"))).andExpect(status().isCreated()));
        long hrRole = role.get("id").asLong();
        JsonNode hr = body(as(admin, post("/api/v1/users"), form("h" + n, List.of(hrRole), List.of(wh), null)).andExpect(status().isCreated()));
        String hrToken = token(login("h" + n, hr.get("temporaryPassword").asText()));

        // Cannot give ADMIN or a role with permissions the manager lacks; can give its own role
        as(hrToken, post("/api/v1/users"), form("x" + n, List.of(roleId("ADMIN")), List.of(), null)).andExpect(status().isForbidden());
        as(hrToken, post("/api/v1/users"), form("x" + n, List.of(roleId("PICKER")), List.of(), null)).andExpect(status().isForbidden());
        as(hrToken, post("/api/v1/users"), form("x" + n, List.of(hrRole), List.of(wh), null)).andExpect(status().isCreated());
        // Cannot build a role with permissions it lacks, nor touch the admin account
        as(hrToken, post("/api/v1/roles"), Map.of("code", "X_" + n.toUpperCase(), "name", "X", "permissions", List.of("REPORT_VIEW")))
                .andExpect(status().isForbidden());
        as(hrToken, post("/api/v1/users/" + data.adminId() + "/reset-password"), null).andExpect(status().isForbidden());

        // Changing the role's permissions ends its users' sessions
        long v = role.get("version").asLong();
        as(admin, put("/api/v1/roles/" + hrRole), Map.of("code", "HR_" + n.toUpperCase(), "name", "Nhân sự " + n,
                "permissions", List.of("USER_MANAGE"), "version", v)).andExpect(status().isOk());
        as(hrToken, get("/api/v1/auth/me"), null).andExpect(status().isUnauthorized());
        // A role in use cannot be deleted; ADMIN is a system role
        as(admin, delete("/api/v1/roles/" + hrRole), null).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("IN_USE"));
        as(admin, delete("/api/v1/roles/" + roleId("ADMIN")), null).andExpect(status().isConflict());
        // The admin cannot lock itself
        as(admin, post("/api/v1/users/" + data.adminId() + "/lock"), null).andExpect(status().isConflict());

        JsonNode perms = body(as(admin, get("/api/v1/permissions"), null).andExpect(status().isOk()));
        assertThat(perms.get(0).get("module").asText()).isEqualTo("masterdata");
        assertThat(perms.findValuesAsText("label")).contains("Duyệt điều chỉnh");
    }

    @Test
    void warehouseSettingsOverrideGlobalValuesWithinLimits() throws Exception {
        JsonNode list = body(as(admin, get("/api/v1/settings?warehouseId=" + wh), null).andExpect(status().isOk()));
        JsonNode recount = find(list, "count.recountPercent");
        assertThat(recount.get("label").asText()).isEqualTo("Ngưỡng đếm lại (%)");
        assertThat(recount.path("warehouseValue").isMissingNode()).isTrue();

        Map<String, Object> values = new HashMap<>();
        values.put("count.recountPercent", 10);
        values.put("outbound.defaultStrategy", "FEFO");
        JsonNode after = body(as(admin, put("/api/v1/settings"), Map.of("warehouseId", wh, "values", values)).andExpect(status().isOk()));
        assertThat(find(after, "count.recountPercent").get("effectiveValue").asInt()).isEqualTo(10);
        assertThat(find(after, "outbound.defaultStrategy").get("warehouseValue").asText()).isEqualTo("FEFO");
        assertThat(jdbc.queryForObject("select value::text from settings where setting_key = 'count.recountPercent' and warehouse_id = ?",
                String.class, wh)).isEqualTo("10");

        as(admin, put("/api/v1/settings"), Map.of("warehouseId", wh, "values", Map.of("count.recountPercent", 150)))
                .andExpect(status().isConflict());
        as(admin, put("/api/v1/settings"), Map.of("warehouseId", wh, "values", Map.of("outbound.defaultStrategy", "RANDOM")))
                .andExpect(status().isBadRequest());
        as(admin, put("/api/v1/settings"), Map.of("warehouseId", wh, "values", Map.of("auth.maxFailedLogins", 3)))
                .andExpect(status().isConflict());
        as(admin, put("/api/v1/settings"), Map.of("warehouseId", wh, "values", Map.of("nope.key", 1))).andExpect(status().isBadRequest());

        // null removes the override: the warehouse falls back to the global value or the default
        // Raw JSON: the application's mapper drops null map values
        String clear = "{\"warehouseId\":" + wh + ",\"values\":{\"count.recountPercent\":null}}";
        JsonNode cleared = body(as(admin, put("/api/v1/settings"), clear).andExpect(status().isOk()));
        assertThat(find(cleared, "count.recountPercent").path("warehouseValue").isMissingNode()).isTrue();

        JsonNode log = body(as(admin, get("/api/v1/audit-logs?entityType=SETTING&entityId=" + wh), null));
        assertThat(log.get("totalElements").asLong()).isEqualTo(3);
    }

    // ---------- helpers

    Map<String, Object> form(String username, List<Long> roles, List<Long> warehouses, Long version) {
        Map<String, Object> m = new HashMap<>();
        m.put("username", username);
        m.put("fullName", "Người dùng " + username);
        m.put("locale", "vi");
        m.put("roleIds", roles);
        m.put("warehouseIds", warehouses);
        m.put("version", version);
        return m;
    }

    long roleId(String code) {
        return jdbc.queryForObject("select id from roles where code = ?", Long.class, code);
    }

    static JsonNode find(JsonNode list, String key) {
        for (JsonNode s : list) {
            if (key.equals(s.get("key").asText())) {
                return s;
            }
        }
        throw new AssertionError(key);
    }

    ResultActions login(String user, String password) throws Exception {
        return mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON).header("Accept-Language", "vi")
                .content(json.writeValueAsString(Map.of("username", user, "password", password))));
    }

    String token(ResultActions r) throws Exception {
        return body(r).get("accessToken").asText();
    }

    ResultActions as(String token, MockHttpServletRequestBuilder req, Object body) throws Exception {
        req.header("Authorization", "Bearer " + token).header("Accept-Language", "vi");
        if (body != null) {
            req.contentType(MediaType.APPLICATION_JSON).content(body instanceof String raw ? raw : json.writeValueAsString(body));
        }
        return mvc.perform(req);
    }

    JsonNode body(ResultActions r) throws Exception {
        return json.readTree(r.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
    }
}
