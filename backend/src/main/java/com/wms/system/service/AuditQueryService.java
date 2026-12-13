package com.wms.system.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.wms.common.i18n.Messages;
import com.wms.common.web.PageResponse;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Audit log browsing (SYS-03): newest first, filtered by user, action, record and business-day period. */
@Service
@Transactional(readOnly = true)
public class AuditQueryService {

    private static final ZoneId ZONE = ZoneId.of("Asia/Ho_Chi_Minh");

    public record AuditEntry(Long id, Instant createdAt, Long userId, String username, String fullName, String action,
                             String actionLabel, String entityType, String entityLabel, Long entityId, JsonNode oldValue,
                             JsonNode newValue, String ipAddress) {
    }

    public record Filter(Long userId, String action, String entityType, Long entityId, LocalDate fromDate, LocalDate toDate) {
    }

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final Messages messages;

    public AuditQueryService(JdbcTemplate jdbc, ObjectMapper json, Messages messages) {
        this.jdbc = jdbc;
        this.json = json;
        this.messages = messages;
    }

    public PageResponse<AuditEntry> search(Filter f, int page, int size) {
        StringBuilder where = new StringBuilder(" where 1 = 1");
        List<Object> args = new ArrayList<>();
        if (f.userId() != null) {
            where.append(" and a.user_id = ?");
            args.add(f.userId());
        }
        if (f.action() != null && !f.action().isBlank()) {
            where.append(" and a.action = ?");
            args.add(f.action());
        }
        if (f.entityType() != null && !f.entityType().isBlank()) {
            where.append(" and a.entity_type = ?");
            args.add(f.entityType());
        }
        if (f.entityId() != null) {
            where.append(" and a.entity_id = ?");
            args.add(f.entityId());
        }
        if (f.fromDate() != null) {
            where.append(" and a.created_at >= ?");
            args.add(Timestamp.from(f.fromDate().atStartOfDay(ZONE).toInstant()));
        }
        if (f.toDate() != null) {
            where.append(" and a.created_at < ?");
            args.add(Timestamp.from(f.toDate().plusDays(1).atStartOfDay(ZONE).toInstant()));
        }
        long total = jdbc.queryForObject("select count(*) from audit_logs a" + where, Long.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(size);
        pageArgs.add((long) page * size);
        List<AuditEntry> rows = jdbc.query("""
                select a.id, a.created_at, a.user_id, u.username, u.full_name, a.action, a.entity_type, a.entity_id,
                       a.old_value::text, a.new_value::text, a.ip_address
                from audit_logs a left join users u on u.id = a.user_id""" + where + " order by a.created_at desc, a.id desc limit ? offset ?",
                (rs, i) -> new AuditEntry(rs.getLong(1), rs.getTimestamp(2).toInstant(), (Long) rs.getObject(3), rs.getString(4),
                        rs.getString(5), rs.getString(6), label("audit.action." + rs.getString(6), rs.getString(6)), rs.getString(7),
                        label("audit.entity." + rs.getString(7), rs.getString(7)), (Long) rs.getObject(8), tree(rs.getString(9)),
                        tree(rs.getString(10)), rs.getString(11)),
                pageArgs.toArray());
        return new PageResponse<>(rows, page, size, total, (int) Math.ceil(total / (double) size));
    }

    /** Distinct actions and record types present in the log, for the filter lists. */
    public List<List<String>> facets() {
        List<String> actions = jdbc.queryForList("select distinct action from audit_logs order by 1", String.class);
        List<String> types = jdbc.queryForList("select distinct entity_type from audit_logs order by 1", String.class);
        return List.of(actions, types);
    }

    public String label(String key, String fallback) {
        String v = messages.get(key);
        return key.equals(v) ? fallback : v;
    }

    private JsonNode tree(String s) {
        if (s == null) {
            return null;
        }
        try {
            return json.readTree(s);
        } catch (Exception e) {
            return null;
        }
    }
}
