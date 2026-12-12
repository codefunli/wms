package com.wms;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;

/** Refresh tokens: HttpOnly cookie, rotation, reuse detection, logout, revocation and PDA lifetime (SYS-01). */
@IntegrationTest
class RefreshTokenApiTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    JdbcTemplate jdbc;

    @Test
    void loginSetsHttpOnlyCookieAndRefreshRotatesIt() throws Exception {
        MockHttpServletResponse login = login(null);
        String setCookie = login.getHeader(HttpHeaders.SET_COOKIE);
        assertThat(setCookie).contains("refresh_token=").contains("HttpOnly").contains("SameSite=Strict")
                .contains("Path=/api/v1/auth").contains("Max-Age=604800");
        String first = cookie(login);
        // Only the hash is stored
        assertThat(jdbc.queryForObject("select count(*) from refresh_tokens where token_hash = ?", Integer.class, first)).isZero();

        MockHttpServletResponse r = refresh(first).andExpect(status().isOk()).andReturn().getResponse();
        String second = cookie(r);
        assertThat(second).isNotBlank().isNotEqualTo(first);
        String access = json.readTree(r.getContentAsString()).get("accessToken").asText();
        mvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + access)).andExpect(status().isOk());

        // Two tabs refreshing together: the old token still works for a moment, without a new cookie
        MockHttpServletResponse grace = refresh(first).andExpect(status().isOk()).andReturn().getResponse();
        assertThat(grace.getHeader(HttpHeaders.SET_COOKIE)).isNull();

        // Later, the old token showing up again means it was copied: the whole session ends
        jdbc.update("update refresh_tokens set revoked_at = now() - interval '5 minutes' where revoke_reason = 'ROTATED' "
                + "and family_id = (select family_id from refresh_tokens where id = (select max(id) from refresh_tokens))");
        refresh(first).andExpect(status().isUnauthorized());
        refresh(second).andExpect(status().isUnauthorized());
        assertThat(jdbc.queryForObject("select count(*) from audit_logs where action = 'REFRESH_TOKEN_REUSE' and created_at > now() - interval '1 minute'",
                Integer.class)).isPositive();
    }

    @Test
    void logoutRevokesAndClearsTheCookie() throws Exception {
        String token = cookie(login(null));
        MockHttpServletResponse out = mvc.perform(post("/api/v1/auth/logout").cookie(new Cookie("refresh_token", token)))
                .andExpect(status().isNoContent()).andReturn().getResponse();
        assertThat(out.getHeader(HttpHeaders.SET_COOKIE)).contains("refresh_token=;").contains("Max-Age=0");
        MockHttpServletResponse denied = refresh(token).andExpect(status().isUnauthorized()).andReturn().getResponse();
        assertThat(denied.getHeader(HttpHeaders.SET_COOKIE)).contains("Max-Age=0");
        mvc.perform(post("/api/v1/auth/refresh")).andExpect(status().isUnauthorized());
        refresh("not-a-token").andExpect(status().isUnauthorized());
    }

    @Test
    void pdaSessionsLastOneShiftAndRevokedUsersCannotRefresh() throws Exception {
        String pda = cookie(login("PDA"));
        Instant expires = jdbc.queryForObject("select expires_at from refresh_tokens where id = (select max(id) from refresh_tokens)",
                java.sql.Timestamp.class).toInstant();
        assertThat(Duration.between(Instant.now(), expires).toHours()).isBetween(11L, 12L);

        // Password reset, lock or role change sets tokens_revoked_at: existing sessions cannot refresh any more
        jdbc.update("update users set tokens_revoked_at = clock_timestamp() + interval '1 second' where username = 'admin'");
        refresh(pda).andExpect(status().isUnauthorized());
        jdbc.update("update users set tokens_revoked_at = null where username = 'admin'");

        String expired = cookie(login(null));
        jdbc.update("update refresh_tokens set expires_at = now() - interval '1 minute' where id = (select max(id) from refresh_tokens)");
        refresh(expired).andExpect(status().isUnauthorized());
    }

    org.springframework.test.web.servlet.ResultActions refresh(String token) throws Exception {
        return mvc.perform(post("/api/v1/auth/refresh").cookie(new Cookie("refresh_token", token)));
    }

    MockHttpServletResponse login(String client) throws Exception {
        Map<String, Object> body = new HashMap<>(Map.of("username", "admin", "password", "admin-test-pass"));
        if (client != null) {
            body.put("client", client);
        }
        return mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)))
                .andExpect(status().isOk()).andReturn().getResponse();
    }

    static String cookie(MockHttpServletResponse res) {
        Cookie c = res.getCookie("refresh_token");
        return c == null ? null : c.getValue();
    }
}
