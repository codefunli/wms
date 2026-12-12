package com.wms.system.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.wms.auth.service.CurrentUser;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * Writes the audit log (SYS-03): who did what to which record, with the values before and after. Entries are part of
 * the caller's transaction, so a rolled back change leaves no entry; login attempts use their own transaction because
 * a failed login rolls back.
 */
@Service
public class AuditService {

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public AuditService(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /** Logs an action of the current user; oldValue / newValue are any objects serialisable to JSON (or null). */
    public void log(String action, String entityType, Long entityId, Object oldValue, Object newValue) {
        write(CurrentUser.idOrNull(), action, entityType, entityId, oldValue, newValue);
    }

    /** Logs an action of a given user, outside the caller's transaction (login success and failure). */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void logSeparately(Long userId, String action, String entityType, Long entityId, Object newValue) {
        write(userId, action, entityType, entityId, null, newValue);
    }

    private void write(Long userId, String action, String entityType, Long entityId, Object oldValue, Object newValue) {
        jdbc.update("""
                insert into audit_logs (user_id, action, entity_type, entity_id, old_value, new_value, ip_address, created_by)
                values (?, ?, ?, ?, ?::jsonb, ?::jsonb, ?, ?)""",
                userId, action, entityType, entityId, toJson(oldValue), toJson(newValue), clientIp(), userId);
    }

    private String toJson(Object v) {
        if (v == null) {
            return null;
        }
        try {
            return json.writeValueAsString(v);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException(e);
        }
    }

    /** First address of X-Forwarded-For when behind a proxy, else the socket address; at most 45 characters (IPv6). */
    private static String clientIp() {
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs)) {
            return null;
        }
        HttpServletRequest req = attrs.getRequest();
        String fwd = req.getHeader("X-Forwarded-For");
        String ip = fwd != null && !fwd.isBlank() ? fwd.split(",")[0].trim() : req.getRemoteAddr();
        return ip == null ? null : ip.length() > 45 ? ip.substring(0, 45) : ip;
    }
}
