package com.wms.auth.service;

import com.wms.system.service.SettingsService;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Refresh tokens (design doc 8.19). The browser keeps the token in an HttpOnly cookie; the database keeps only its
 * SHA-256 hash. Every refresh rotates the token: the old one is marked ROTATED and a new one joins the same family.
 * Presenting a rotated token again means it was copied, so the whole family is revoked (REUSE) and that session ends.
 * A short grace period lets two tabs refresh at the same moment without tripping the reuse check.
 */
@Service
public class RefreshTokenService {

    private static final Logger log = LoggerFactory.getLogger(RefreshTokenService.class);
    static final Duration REUSE_GRACE = Duration.ofSeconds(30);
    private static final SecureRandom RANDOM = new SecureRandom();

    public enum Client { WEB, PDA }

    /** What the session may carry: who it is, and in which client it was opened. */
    public record Session(Long userId, Client client) {
    }

    /** Result of a refresh. A null token means the grace case: a new access token, but no new cookie. */
    public record Rotation(Outcome outcome, Session session, String token, Duration ttl) {
    }

    public enum Outcome { ROTATED, GRACE, INVALID, REUSED, LOCKED }

    /** The live token behind a cookie, for locking and unlocking. */
    public record Live(Long id, Long userId, UUID family, boolean locked, int pinFailures) {
    }

    private final JdbcTemplate jdbc;
    private final SettingsService settings;

    public RefreshTokenService(JdbcTemplate jdbc, SettingsService settings) {
        this.jdbc = jdbc;
        this.settings = settings;
    }

    /** Opens a new family (a login). Returns the raw token for the cookie. */
    @Transactional
    public String issue(Long userId, Client client, String userAgent, String ip) {
        return insert(userId, client, UUID.randomUUID(), userAgent, ip);
    }

    public Duration ttl(Client client) {
        String key = client == Client.PDA ? SettingsService.AUTH_PDA_REFRESH_TTL_HOURS : SettingsService.AUTH_REFRESH_TTL_HOURS;
        int def = client == Client.PDA ? 12 : 168;
        return Duration.ofHours(settings.number(key, null, BigDecimal.valueOf(def)).longValue());
    }

    /**
     * Checks the presented token and replaces it. Does not throw: a reuse must stay recorded (family revoked) even
     * though the caller answers 401, so the outcome is returned and the transaction commits.
     */
    @Transactional
    public Rotation rotate(String raw, String userAgent, String ip) {
        if (raw == null || raw.isBlank()) {
            return new Rotation(Outcome.INVALID, null, null, null);
        }
        List<Object[]> rows = jdbc.query("""
                select t.id, t.user_id, t.family_id, t.client, t.expires_at, t.revoked_at, t.revoke_reason, t.created_at,
                       u.status, u.tokens_revoked_at, t.locked_at
                from refresh_tokens t join users u on u.id = t.user_id
                where t.token_hash = ? for update of t""",
                (rs, i) -> new Object[] {rs.getLong(1), rs.getLong(2), rs.getObject(3, UUID.class), rs.getString(4),
                        rs.getTimestamp(5).toInstant(), instant(rs.getTimestamp(6)), rs.getString(7),
                        rs.getTimestamp(8).toInstant(), rs.getString(9), instant(rs.getTimestamp(10)),
                        instant(rs.getTimestamp(11))}, hash(raw));
        if (rows.isEmpty()) {
            return new Rotation(Outcome.INVALID, null, null, null);
        }
        Object[] r = rows.get(0);
        long id = (Long) r[0];
        Session session = new Session((Long) r[1], Client.valueOf((String) r[3]));
        UUID family = (UUID) r[2];
        Instant now = Instant.now();
        Instant revokedAt = (Instant) r[5];
        if (revokedAt != null) {
            if ("ROTATED".equals(r[6])) {
                if (revokedAt.plus(REUSE_GRACE).isAfter(now) && activeSuccessor(family)) {
                    return new Rotation(Outcome.GRACE, session, null, null);
                }
                revokeFamily(family, "REUSE");
                log.warn("Refresh token reuse for user {}: session family {} revoked", session.userId(), family);
                return new Rotation(Outcome.REUSED, session, null, null);
            }
            return new Rotation(Outcome.INVALID, session, null, null);
        }
        Instant userRevoked = (Instant) r[9];
        boolean userBlocked = !"ACTIVE".equals(r[8]) || userRevoked != null && ((Instant) r[7]).isBefore(userRevoked);
        if (((Instant) r[4]).isBefore(now) || userBlocked) {
            jdbc.update("update refresh_tokens set revoked_at = now(), revoke_reason = 'REVOKED' where id = ?", id);
            return new Rotation(Outcome.INVALID, session, null, null);
        }
        if (r[10] != null) {
            // A locked session only reopens through the PIN (design doc 8.27): a reload must not get past the lock
            return new Rotation(Outcome.LOCKED, session, null, null);
        }
        jdbc.update("update refresh_tokens set revoked_at = now(), revoke_reason = 'ROTATED', last_used_at = now() where id = ?", id);
        String next = insert(session.userId(), session.client(), family, userAgent, ip);
        return new Rotation(Outcome.ROTATED, session, next, ttl(session.client()));
    }

    /** The unrevoked, unexpired token behind a cookie, locked for update; null when there is none. */
    @Transactional
    public Live live(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        List<Live> rows = jdbc.query("""
                select id, user_id, family_id, locked_at is not null, pin_failures from refresh_tokens
                where token_hash = ? and revoked_at is null and expires_at > now() for update""",
                (rs, i) -> new Live(rs.getLong(1), rs.getLong(2), rs.getObject(3, UUID.class), rs.getBoolean(4), rs.getInt(5)), hash(raw));
        return rows.isEmpty() ? null : rows.get(0);
    }

    @Transactional
    public void lock(Long id) {
        jdbc.update("update refresh_tokens set locked_at = coalesce(locked_at, now()) where id = ?", id);
    }

    @Transactional
    public void unlock(Long id) {
        jdbc.update("update refresh_tokens set locked_at = null, pin_failures = 0 where id = ?", id);
    }

    /** Counts a wrong PIN; returns the failures so far. */
    @Transactional
    public int pinFailed(Long id) {
        return jdbc.queryForObject("update refresh_tokens set pin_failures = pin_failures + 1 where id = ? returning pin_failures",
                Integer.class, id);
    }

    @Transactional
    public void revokeFamily(UUID family) {
        revokeFamily(family, "PIN_FAILED");
    }

    /** Logout: ends this session only. Returns the user, if the token was known, for the audit log. */
    @Transactional
    public Long revoke(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        List<Long> users = jdbc.queryForList("""
                update refresh_tokens set revoked_at = now(), revoke_reason = 'LOGOUT'
                where token_hash = ? and revoked_at is null returning user_id""", Long.class, hash(raw));
        return users.isEmpty() ? null : users.get(0);
    }

    /** Removes tokens that can no longer be used; a month of history is kept to answer "who was signed in". */
    @Scheduled(cron = "0 45 2 * * *", zone = "Asia/Ho_Chi_Minh")
    public void cleanUp() {
        int n = jdbc.update("""
                delete from refresh_tokens
                where expires_at < now() - interval '30 days' or revoked_at < now() - interval '30 days'""");
        if (n > 0) {
            log.info("Removed {} old refresh tokens", n);
        }
    }

    private boolean activeSuccessor(UUID family) {
        Integer n = jdbc.queryForObject("select count(*) from refresh_tokens where family_id = ? and revoked_at is null",
                Integer.class, family);
        return n != null && n > 0;
    }

    private void revokeFamily(UUID family, String reason) {
        jdbc.update("update refresh_tokens set revoked_at = now(), revoke_reason = ? where family_id = ? and revoked_at is null",
                reason, family);
    }

    private String insert(Long userId, Client client, UUID family, String userAgent, String ip) {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        // Application time, not now(): a password change in the same transaction sets tokens_revoked_at from it too
        Instant now = Instant.now();
        String raw = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        jdbc.update("""
                insert into refresh_tokens (user_id, token_hash, family_id, client, expires_at, user_agent, ip, created_by, created_at)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?)""",
                userId, hash(raw), family, client.name(), Timestamp.from(now.plus(ttl(client))),
                cut(userAgent, 255), cut(ip, 45), userId, Timestamp.from(now));
        return raw;
    }

    static String hash(String raw) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }

    private static String cut(String s, int max) {
        return s == null ? null : s.length() > max ? s.substring(0, max) : s;
    }
}
