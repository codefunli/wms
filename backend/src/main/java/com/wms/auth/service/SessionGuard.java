package com.wms.auth.service;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Rejects access tokens of locked users and tokens issued before users.tokens_revoked_at, so locking an account,
 * resetting a password or changing roles takes effect at once instead of when the token expires. The answer per user
 * is cached for a few seconds; this instance forgets its entry immediately when it makes the change itself.
 */
@Component
public class SessionGuard {

    private static final Duration CACHE = Duration.ofSeconds(10);

    private record State(boolean locked, Instant revokedAt, Instant loadedAt) {
    }

    private final JdbcTemplate jdbc;
    private final Clock clock = Clock.systemUTC();
    private final Map<Long, State> cache = new ConcurrentHashMap<>();

    public SessionGuard(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public boolean accepts(Long userId, Instant issuedAt) {
        Instant now = clock.instant();
        State s = cache.get(userId);
        if (s == null || s.loadedAt().plus(CACHE).isBefore(now)) {
            s = load(userId, now);
            cache.put(userId, s);
        }
        if (s.locked()) {
            return false;
        }
        // Tokens carry milliseconds: compare at that precision so a token issued right after the revocation is accepted
        return s.revokedAt() == null || issuedAt == null || !issuedAt.isBefore(s.revokedAt().truncatedTo(ChronoUnit.MILLIS));
    }

    public void forget(Long userId) {
        cache.remove(userId);
    }

    private State load(Long userId, Instant now) {
        List<State> rows = jdbc.query("select status, tokens_revoked_at from users where id = ?", (rs, i) -> {
            Timestamp t = rs.getTimestamp(2);
            return new State(!"ACTIVE".equals(rs.getString(1)), t == null ? null : t.toInstant(), now);
        }, userId);
        return rows.isEmpty() ? new State(true, null, now) : rows.get(0);
    }
}
