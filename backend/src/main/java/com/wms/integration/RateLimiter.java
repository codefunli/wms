package com.wms.integration;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

/**
 * Per-client request limit with a sliding window of one minute, estimated from two fixed one-minute counters:
 * used = previous * (share of the previous minute still inside the window) + current. A refused call is not counted,
 * so a client that keeps retrying gets through again as soon as the window slides.
 */
public abstract class RateLimiter {

    static final Duration WINDOW = Duration.ofMinutes(1);

    /** allowed, the limit, calls left in the window, seconds until a refused client should retry. */
    public record Decision(boolean allowed, int limit, int remaining, long retryAfterSeconds) {
    }

    public Decision acquire(long clientId, int limit, Instant now) {
        long ms = now.toEpochMilli();
        long minute = ms / WINDOW.toMillis();
        double elapsed = (ms % WINDOW.toMillis()) / (double) WINDOW.toMillis();
        long[] counts = increment(clientId, minute);
        long current = counts[0];
        double used = counts[1] * (1 - elapsed) + current;
        if (used > limit) {
            decrement(clientId, minute);
            // Time until the previous minute's weight has dropped enough to free one call; at most the rest of this minute
            long wait = counts[1] == 0 ? (long) Math.ceil((1 - elapsed) * WINDOW.toSeconds())
                    : (long) Math.ceil(Math.min(1 - elapsed, (used - limit) / counts[1]) * WINDOW.toSeconds());
            return new Decision(false, limit, 0, Math.max(1, wait));
        }
        return new Decision(true, limit, (int) Math.max(0, Math.floor(limit - used)), 0);
    }

    /** Adds one call to the current minute; returns {current minute, previous minute}. */
    protected abstract long[] increment(long clientId, long minute);

    protected abstract void decrement(long clientId, long minute);

    /** Shared by every server through Redis. */
    public static class Redis extends RateLimiter {

        private static final DefaultRedisScript<List> INCR = new DefaultRedisScript<>("""
                local c = redis.call('INCR', KEYS[1])
                if c == 1 then redis.call('PEXPIRE', KEYS[1], ARGV[1]) end
                return {c, tonumber(redis.call('GET', KEYS[2]) or '0')}""", List.class);

        private final StringRedisTemplate redis;

        public Redis(StringRedisTemplate redis) {
            this.redis = redis;
        }

        @Override
        protected long[] increment(long clientId, long minute) {
            List<?> r = redis.execute(INCR, List.of(key(clientId, minute), key(clientId, minute - 1)),
                    String.valueOf(WINDOW.toMillis() * 2));
            return new long[] {((Number) r.get(0)).longValue(), ((Number) r.get(1)).longValue()};
        }

        @Override
        protected void decrement(long clientId, long minute) {
            redis.opsForValue().decrement(key(clientId, minute));
        }

        private static String key(long clientId, long minute) {
            return "wms:rl:" + clientId + ":" + minute;
        }
    }

    /** One server only (tests, local runs without Redis). */
    public static class Memory extends RateLimiter {

        private final Map<String, AtomicLong> counters = new ConcurrentHashMap<>();

        @Override
        protected long[] increment(long clientId, long minute) {
            counters.keySet().removeIf(k -> Long.parseLong(k.substring(k.indexOf(':') + 1)) < minute - 1);
            long c = counters.computeIfAbsent(clientId + ":" + minute, k -> new AtomicLong()).incrementAndGet();
            AtomicLong p = counters.get(clientId + ":" + (minute - 1));
            return new long[] {c, p == null ? 0 : p.get()};
        }

        @Override
        protected void decrement(long clientId, long minute) {
            AtomicLong c = counters.get(clientId + ":" + minute);
            if (c != null) {
                c.decrementAndGet();
            }
        }

        /** Tests start each case from an empty window. */
        public void clear() {
            counters.clear();
        }
    }
}
