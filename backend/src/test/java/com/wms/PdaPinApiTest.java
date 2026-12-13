package com.wms;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/** PDA unlock PIN (design doc 8.27): a locked session refuses refresh, reopens with the PIN, ends after too many misses. */
@IntegrationTest
class PdaPinApiTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    JdbcTemplate jdbc;

    @AfterEach
    void clearPin() {
        jdbc.update("update users set pin_hash = null, pin_set_at = null where username = 'admin'");
    }

    @Test
    void lockedSessionReopensOnlyWithThePinAndEndsAfterTooManyMisses() throws Exception {
        MockHttpServletResponse login = login();
        String access = json.readTree(login.getContentAsString()).get("accessToken").asText();
        String token = RefreshTokenApiTest.cookie(login);
        assertThat(json.readTree(login.getContentAsString()).at("/user/hasPin").asBoolean()).isFalse();
        assertThat(json.readTree(login.getContentAsString()).at("/user/pdaLockMinutes").asInt()).isEqualTo(10);

        // No PIN: nothing to unlock with, so no lock
        lock(token).andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("PIN_NOT_SET"));

        // Setting the PIN asks for the password again and refuses trivial PINs
        setPin(access, "wrong-pass", "2580").andExpect(jsonPath("$.code").value("WRONG_PASSWORD"));
        for (String weak : new String[] {"123", "1111", "1234", "9876", "12a4", "1234567"}) {
            setPin(access, "admin-test-pass", weak).andExpect(jsonPath("$.code").value("PIN_WEAK"));
        }
        setPin(access, "admin-test-pass", "2580").andExpect(status().isOk()).andExpect(jsonPath("$.hasPin").value(true));
        assertThat(jdbc.queryForObject("select pin_hash from users where username = 'admin'", String.class)).startsWith("$2");

        // Locked: a reload (refresh) does not get past the lock, and the cookie is kept for the PIN
        lock(token).andExpect(status().isNoContent());
        MockHttpServletResponse locked = refresh(token).andExpect(status().isLocked())
                .andExpect(jsonPath("$.code").value("SESSION_LOCKED")).andReturn().getResponse();
        assertThat(locked.getHeader(HttpHeaders.SET_COOKIE)).isNull();

        unlock(token, "0000").andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("PIN_INVALID"));
        MockHttpServletResponse open = unlock(token, "2580").andExpect(status().isOk()).andExpect(jsonPath("$.accessToken").isNotEmpty())
                .andReturn().getResponse();
        String next = RefreshTokenApiTest.cookie(open);
        assertThat(next).isNotBlank().isNotEqualTo(token);
        // The wrong attempt before was forgiven by the right PIN
        assertThat(jdbc.queryForObject("select pin_failures from refresh_tokens where token_hash = encode(sha256(?::bytea), 'hex')",
                Integer.class, next)).isZero();
        String again = RefreshTokenApiTest.cookie(refresh(next).andExpect(status().isOk()).andReturn().getResponse());

        // Too many wrong PINs end the session: only the password gets back in
        lock(again).andExpect(status().isNoContent());
        for (int left = 4; left >= 1; left--) {
            unlock(again, "1357").andExpect(jsonPath("$.code").value("PIN_INVALID")).andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString(String.valueOf(left))));
        }
        MockHttpServletResponse out = unlock(again, "1357").andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("PIN_ATTEMPTS_EXCEEDED")).andReturn().getResponse();
        assertThat(out.getHeader(HttpHeaders.SET_COOKIE)).contains("Max-Age=0");
        unlock(again, "2580").andExpect(status().isUnauthorized());
        refresh(again).andExpect(status().isUnauthorized());
        assertThat(jdbc.queryForObject("select count(*) from audit_logs where action = 'PIN_ATTEMPTS_EXCEEDED' and created_at > now() - interval '1 minute'",
                Integer.class)).isPositive();

        // Removing the PIN
        String fresh = json.readTree(login().getContentAsString()).get("accessToken").asText();
        mvc.perform(delete("/api/v1/auth/me/pin").header("Authorization", "Bearer " + fresh)).andExpect(status().isOk())
                .andExpect(jsonPath("$.hasPin").value(false));
        mvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + fresh)).andExpect(jsonPath("$.hasPin").value(false));
    }

    ResultActions setPin(String access, String password, String pin) throws Exception {
        return mvc.perform(put("/api/v1/auth/me/pin").header("Authorization", "Bearer " + access).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("currentPassword", password, "pin", pin))));
    }

    ResultActions lock(String token) throws Exception {
        return mvc.perform(post("/api/v1/auth/lock").cookie(new Cookie("refresh_token", token)));
    }

    ResultActions unlock(String token, String pin) throws Exception {
        return mvc.perform(post("/api/v1/auth/unlock").cookie(new Cookie("refresh_token", token)).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("pin", pin))));
    }

    ResultActions refresh(String token) throws Exception {
        return mvc.perform(post("/api/v1/auth/refresh").cookie(new Cookie("refresh_token", token)));
    }

    MockHttpServletResponse login() throws Exception {
        return mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("username", "admin", "password", "admin-test-pass", "client", "PDA"))))
                .andExpect(status().isOk()).andReturn().getResponse();
    }
}
