package com.wms.integration;

import com.wms.auth.service.AuthenticatedUser;
import com.wms.auth.service.CurrentUser;
import com.wms.common.error.ApiException;
import com.wms.common.error.ErrorCode;
import com.wms.common.web.Versions;
import com.wms.integration.IntegrationDtos.ClientRequest;
import com.wms.integration.IntegrationDtos.ClientView;
import com.wms.integration.IntegrationDtos.ClientWithKey;
import com.wms.system.service.AuditService;
import com.wms.system.service.SettingsService;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * API clients of external systems (design doc 8.23). A key looks like wms_7KQ2M4XA_<32 random characters>; only its
 * SHA-256 is stored, the first part is kept to recognise it on screen. Each client acts through a service account
 * (users.is_service) so documents and the audit log name it; its warehouses are that account's user_warehouses.
 */
@Service
public class ApiClientService {

    private static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final Duration TOUCH_EVERY = Duration.ofMinutes(1);
    private static final java.math.BigDecimal DEFAULT_RATE_LIMIT = java.math.BigDecimal.valueOf(600);

    /** What the API key filter needs per request; cached briefly so a key check is not a query every call. */
    public record Principal(long clientId, AuthenticatedUser user, boolean active, Instant expiresAt, int rateLimit,
                            Instant loadedAt) {
    }

    private final JdbcTemplate jdbc;
    private final AuditService audit;
    private final SecureRandom random = new SecureRandom();
    private final Map<String, Principal> cache = new ConcurrentHashMap<>();
    private final Map<Long, Instant> touched = new ConcurrentHashMap<>();

    private final SettingsService settings;

    public ApiClientService(JdbcTemplate jdbc, AuditService audit, SettingsService settings) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.settings = settings;
    }

    // ---- authentication ----

    /** The principal of a valid, active, unexpired key; empty otherwise. */
    public Optional<Principal> authenticate(String rawKey) {
        if (rawKey == null || rawKey.length() < 20 || rawKey.length() > 100) {
            return Optional.empty();
        }
        String hash = sha256(rawKey);
        Instant now = Instant.now();
        Principal p = cache.get(hash);
        if (p == null || p.loadedAt().plusSeconds(10).isBefore(now)) {
            p = load(hash, now);
            if (p == null) {
                cache.remove(hash);
                return Optional.empty();
            }
            cache.put(hash, p);
        }
        if (!p.active() || (p.expiresAt() != null && p.expiresAt().isBefore(now))) {
            return Optional.empty();
        }
        touch(p.clientId(), now);
        return Optional.of(p);
    }

    private Principal load(String hash, Instant now) {
        List<Principal> rows = jdbc.query("""
                select c.id, c.code, c.scopes, c.is_active and u.status = 'ACTIVE', c.expires_at, u.id, c.rate_limit_per_minute,
                       c.owner_id
                from api_clients c join users u on u.id = c.user_id where c.key_hash = ?""", (rs, i) -> {
            long userId = rs.getLong(6);
            Set<String> scopes = Arrays.stream(rs.getString(3).split(",")).map(s -> "SCOPE_" + s.trim())
                    .collect(Collectors.toUnmodifiableSet());
            Set<Long> warehouses = Set.copyOf(jdbc.queryForList(
                    "select warehouse_id from user_warehouses where user_id = ?", Long.class, userId));
            Timestamp exp = rs.getTimestamp(5);
            int own = rs.getInt(7);
            int limit = rs.wasNull() ? defaultRateLimit() : own;
            Long owner = rs.getObject(8) == null ? null : rs.getLong(8);
            return new Principal(rs.getLong(1), new AuthenticatedUser(userId, "api." + rs.getString(2).toLowerCase(Locale.ROOT),
                    scopes, warehouses, false, owner), rs.getBoolean(4), exp == null ? null : exp.toInstant(), limit, now);
        }, hash);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /** Calls per minute for clients without a limit of their own (setting integration.rateLimitPerMinute). */
    public int defaultRateLimit() {
        return settings.number(SettingsService.INTEGRATION_RATE_LIMIT, null, DEFAULT_RATE_LIMIT).intValue();
    }

    private void touch(long clientId, Instant now) {
        Instant last = touched.get(clientId);
        if (last == null || last.plus(TOUCH_EVERY).isBefore(now)) {
            touched.put(clientId, now);
            jdbc.update("update api_clients set last_used_at = ? where id = ?", Timestamp.from(now), clientId);
        }
    }

    // ---- administration ----

    @Transactional(readOnly = true)
    public List<ClientView> list() {
        return jdbc.queryForList("select id from api_clients order by code", Long.class).stream().map(this::view).toList();
    }

    @Transactional(readOnly = true)
    public ClientView get(Long id) {
        return view(id);
    }

    @Transactional
    public ClientWithKey create(ClientRequest req) {
        String code = req.code().trim().toUpperCase(Locale.ROOT);
        String scopes = scopes(req.scopes());
        checkWarehouses(req.warehouseIds());
        checkOwner(req.ownerId());
        if (jdbc.queryForObject("select count(*) from api_clients where code = ?", Integer.class, code) > 0) {
            throw new ApiException(ErrorCode.DUPLICATE_CODE, code);
        }
        String username = "api." + code.toLowerCase(Locale.ROOT);
        if (jdbc.queryForObject("select count(*) from users where username = ?", Integer.class, username) > 0) {
            throw new ApiException(ErrorCode.DUPLICATE_CODE, username);
        }
        // "!" is no BCrypt hash, so the service account can never sign in with a password
        Long userId = jdbc.queryForObject("""
                insert into users (username, password_hash, full_name, is_service, created_by) values (?, '!', ?, true, ?)
                returning id""", Long.class, username, req.name().trim(), CurrentUser.idOrNull());
        setWarehouses(userId, req.warehouseIds());
        String key = newKey();
        Long id = jdbc.queryForObject("""
                insert into api_clients (code, name, user_id, key_prefix, key_hash, scopes, expires_at, rate_limit_per_minute, created_by, owner_id)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?) returning id""", Long.class, code, req.name().trim(), userId,
                prefix(key), sha256(key), scopes, ts(req.expiresAt()), req.rateLimitPerMinute(), CurrentUser.idOrNull(), req.ownerId());
        ClientView v = view(id);
        audit.log("CREATE", "API_CLIENT", id, null, v);
        return new ClientWithKey(v, key);
    }

    @Transactional
    public ClientView update(Long id, ClientRequest req) {
        ClientView before = locked(id, req.version());
        checkWarehouses(req.warehouseIds());
        checkOwner(req.ownerId());
        jdbc.update("""
                update api_clients set name = ?, scopes = ?, expires_at = ?, rate_limit_per_minute = ?, owner_id = ?, version = version + 1,
                updated_at = now(), updated_by = ? where id = ?""", req.name().trim(), scopes(req.scopes()),
                ts(req.expiresAt()), req.rateLimitPerMinute(), req.ownerId(), CurrentUser.idOrNull(), id);
        jdbc.update("update users set full_name = ?, updated_at = now() where id = ?", req.name().trim(), before.userId());
        setWarehouses(before.userId(), req.warehouseIds());
        cache.clear();
        ClientView after = view(id);
        audit.log("UPDATE", "API_CLIENT", id, before, after);
        return after;
    }

    /** A new key replaces the old one at once; the system using it must be given the new key. */
    @Transactional
    public ClientWithKey rotate(Long id, Long version) {
        locked(id, version);
        String key = newKey();
        jdbc.update("""
                update api_clients set key_prefix = ?, key_hash = ?, version = version + 1, updated_at = now(),
                updated_by = ? where id = ?""", prefix(key), sha256(key), CurrentUser.idOrNull(), id);
        cache.clear();
        audit.log("API_KEY_ROTATE", "API_CLIENT", id, null, Map.of("keyPrefix", prefix(key)));
        return new ClientWithKey(view(id), key);
    }

    @Transactional
    public ClientView setActive(Long id, Long version, boolean active) {
        locked(id, version);
        jdbc.update("update api_clients set is_active = ?, version = version + 1, updated_at = now(), updated_by = ? where id = ?",
                active, CurrentUser.idOrNull(), id);
        cache.clear();
        audit.log(active ? "ACTIVATE" : "DEACTIVATE", "API_CLIENT", id, null, null);
        return view(id);
    }

    private ClientView locked(Long id, Long version) {
        List<Long> v = jdbc.queryForList("select version from api_clients where id = ? for update", Long.class, id);
        if (v.isEmpty()) {
            throw ApiException.notFound("apiClient", id);
        }
        Versions.check(version, v.get(0));
        return view(id);
    }

    private ClientView view(Long id) {
        List<ClientView> rows = jdbc.query("""
                select c.id, c.code, c.name, c.user_id, c.key_prefix, c.scopes, c.is_active, c.expires_at, c.last_used_at,
                       c.created_at, c.version, (select count(*) from webhooks w where w.client_id = c.id), c.rate_limit_per_minute,
                       c.owner_id, (select o.code from owners o where o.id = c.owner_id)
                from api_clients c where c.id = ?""", (rs, i) -> new ClientView(rs.getLong(1), rs.getString(2),
                rs.getString(3), rs.getLong(4), rs.getString(5), List.of(rs.getString(6).split(",")), jdbc.queryForList(
                        "select warehouse_id from user_warehouses where user_id = ? order by warehouse_id", Long.class,
                        rs.getLong(4)), rs.getBoolean(7), instant(rs.getTimestamp(8)), instant(rs.getTimestamp(9)),
                instant(rs.getTimestamp(10)), rs.getLong(11), rs.getInt(12), (Integer) rs.getObject(13),
                rs.getObject(14) == null ? null : rs.getLong(14), rs.getString(15)), id);
        if (rows.isEmpty()) {
            throw ApiException.notFound("apiClient", id);
        }
        return rows.get(0);
    }

    private void setWarehouses(Long userId, List<Long> warehouseIds) {
        jdbc.update("delete from user_warehouses where user_id = ?", userId);
        for (Long wh : new LinkedHashSet<>(warehouseIds)) {
            jdbc.update("insert into user_warehouses (user_id, warehouse_id) values (?, ?)", userId, wh);
        }
    }

    /** A client bound to an owner (a 3PL client's own system) sees and creates only that owner's data. */
    private void checkOwner(Long ownerId) {
        if (ownerId != null && jdbc.queryForObject("select count(*) from owners where id = ?", Integer.class, ownerId) == 0) {
            throw ApiException.notFound("owner", ownerId);
        }
    }

    private void checkWarehouses(List<Long> ids) {
        for (Long id : ids) {
            if (id == null || jdbc.queryForObject("select count(*) from warehouses where id = ?", Integer.class, id) == 0) {
                throw ApiException.notFound("warehouse", id);
            }
        }
    }

    private static String scopes(List<String> requested) {
        Set<String> s = new LinkedHashSet<>();
        for (String r : requested) {
            String v = r == null ? "" : r.trim();
            if (!IntegrationDtos.SCOPES.contains(v)) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, 1);
            }
            s.add(v);
        }
        return String.join(",", s);
    }

    private String newKey() {
        return "wms_" + randomText(8) + "_" + randomText(32);
    }

    private String randomText(int n) {
        StringBuilder b = new StringBuilder(n);
        for (int i = 0; i < n; i++) {
            b.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
        }
        return b.toString();
    }

    private static String prefix(String key) {
        return key.substring(0, 12);
    }

    static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Timestamp ts(Instant i) {
        return i == null ? null : Timestamp.from(i);
    }

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }
}
