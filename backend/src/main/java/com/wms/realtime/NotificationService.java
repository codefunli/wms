package com.wms.realtime;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.wms.auth.service.CurrentUser;
import com.wms.common.error.ApiException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Personal notifications (design doc 8.22, SYS-05). Stored in the same transaction as the change that causes them,
 * pushed to /user/queue/notifications after commit. Text is not stored: the code and its parameters are translated
 * by the client in the language the user has chosen.
 */
@Service
public class NotificationService {

    public static final String TASK_ASSIGNED = "TASK_ASSIGNED";
    public static final String ADJUSTMENT_PENDING = "ADJUSTMENT_PENDING";
    public static final String ADJUSTMENT_APPROVED = "ADJUSTMENT_APPROVED";
    public static final String ADJUSTMENT_REJECTED = "ADJUSTMENT_REJECTED";
    public static final String TRANSFER_IN_TRANSIT = "TRANSFER_IN_TRANSIT";
    public static final String STOCK_ALERTS = "STOCK_ALERTS";

    public record NotificationView(Long id, String code, Map<String, Object> params, String link, Long warehouseId,
                                   Instant createdAt, Instant readAt) {
    }

    public record Page(List<NotificationView> items, int unread) {
    }

    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {
    };

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final RealtimePublisher publisher;
    private final com.wms.realtime.push.PushService push;

    public NotificationService(JdbcTemplate jdbc, ObjectMapper json, RealtimePublisher publisher,
                               com.wms.realtime.push.PushService push) {
        this.push = push;
        this.jdbc = jdbc;
        this.json = json;
        this.publisher = publisher;
    }

    /** Notifies one user. Joins the caller's transaction, so nothing is sent if the change is rolled back. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void notify(Long userId, Long warehouseId, String code, Map<String, ?> params, String link) {
        if (userId == null) {
            return;
        }
        Instant now = Instant.now();
        Long id = jdbc.queryForObject("""
                insert into notifications (user_id, warehouse_id, code, params, link, created_at, created_by)
                values (?, ?, ?, ?::jsonb, ?, ?, ?) returning id""", Long.class,
                userId, warehouseId, code, write(params), link, Timestamp.from(now), CurrentUser.idOrNull());
        NotificationView view = new NotificationView(id, code, params == null ? Map.of() : Map.copyOf(params), link,
                warehouseId, now, null);
        publisher.toUser(userId, view);
        // Devices of a user with no WMS page open get it as a system notification (design doc 8.28)
        push.notified(userId, view);
    }

    /**
     * Notifies every active user who holds the permission in the warehouse (administrators always do), except the
     * user who caused it: they already know.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public int notifyPermission(Long warehouseId, String permission, String code, Map<String, ?> params, String link) {
        Long me = CurrentUser.idOrNull();
        int n = 0;
        for (Long userId : holders(warehouseId, permission)) {
            if (!Objects.equals(userId, me)) {
                notify(userId, warehouseId, code, params, link);
                n++;
            }
        }
        return n;
    }

    Collection<Long> holders(Long warehouseId, String permission) {
        return new LinkedHashSet<>(jdbc.queryForList("""
                select distinct u.id from users u
                join user_roles ur on ur.user_id = u.id
                join roles r on r.id = ur.role_id
                left join role_permissions rp on rp.role_id = r.id
                left join permissions p on p.id = rp.permission_id
                where u.status = 'ACTIVE'
                  and (r.code = 'ADMIN' or (p.code = ? and exists (
                       select 1 from user_warehouses uw where uw.user_id = u.id and uw.warehouse_id = ?)))
                order by u.id""", Long.class, permission, warehouseId));
    }

    @Transactional(readOnly = true)
    public Page mine(boolean unreadOnly, int limit) {
        Long me = CurrentUser.require().id();
        List<NotificationView> items = jdbc.query("""
                select id, code, params::text, link, warehouse_id, created_at, read_at from notifications
                where user_id = ? and (? = false or read_at is null) order by id desc limit ?""",
                (rs, i) -> new NotificationView(rs.getLong(1), rs.getString(2), read(rs.getString(3)), rs.getString(4),
                        (Long) rs.getObject(5), rs.getTimestamp(6).toInstant(),
                        rs.getTimestamp(7) == null ? null : rs.getTimestamp(7).toInstant()),
                me, unreadOnly, Math.max(1, Math.min(limit, 100)));
        return new Page(items, unread(me));
    }

    @Transactional
    public int markRead(Long id) {
        Long me = CurrentUser.require().id();
        int n = jdbc.update("update notifications set read_at = now() where id = ? and user_id = ? and read_at is null", id, me);
        if (n == 0 && jdbc.queryForObject("select count(*) from notifications where id = ? and user_id = ?",
                Integer.class, id, me) == 0) {
            throw ApiException.notFound("notification", id);
        }
        return unread(me);
    }

    @Transactional
    public int markAllRead() {
        Long me = CurrentUser.require().id();
        jdbc.update("update notifications set read_at = now() where user_id = ? and read_at is null", me);
        return 0;
    }

    /** Read notifications older than 90 days are of no use any more. */
    @org.springframework.scheduling.annotation.Scheduled(cron = "0 50 2 * * *", zone = "Asia/Ho_Chi_Minh")
    public void cleanUp() {
        jdbc.update("delete from notifications where read_at < now() - interval '90 days'");
    }

    private int unread(Long userId) {
        Integer n = jdbc.queryForObject("select count(*) from notifications where user_id = ? and read_at is null",
                Integer.class, userId);
        return n == null ? 0 : n;
    }

    private String write(Map<String, ?> params) {
        try {
            return params == null ? null : json.writeValueAsString(params);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException(e);
        }
    }

    private Map<String, Object> read(String s) {
        try {
            return s == null ? Map.of() : json.readValue(s, MAP);
        } catch (JsonProcessingException e) {
            return Map.of();
        }
    }
}
