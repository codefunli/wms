package com.wms.common.idempotency;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import org.springframework.data.redis.core.StringRedisTemplate;

/** Keys live in Redis so every backend instance sees them; SET NX makes the claim atomic across instances. */
public class RedisIdempotencyStore implements IdempotencyStore {

    private final StringRedisTemplate redis;
    private final ObjectMapper json;

    public RedisIdempotencyStore(StringRedisTemplate redis, ObjectMapper json) {
        this.redis = redis;
        this.json = json;
    }

    @Override
    public Entry claim(String key, Entry inProgress, Duration ttl) {
        Boolean ok = redis.opsForValue().setIfAbsent(key, write(inProgress), ttl);
        if (Boolean.TRUE.equals(ok)) {
            return null;
        }
        String raw = redis.opsForValue().get(key);
        // Expired between the two calls: try once more
        if (raw == null) {
            return Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(key, write(inProgress), ttl)) ? null : inProgress;
        }
        return read(raw);
    }

    @Override
    public void save(String key, Entry done, Duration ttl) {
        redis.opsForValue().set(key, write(done), ttl);
    }

    @Override
    public void remove(String key) {
        redis.delete(key);
    }

    private String write(Entry e) {
        try {
            return json.writeValueAsString(e);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private Entry read(String raw) {
        try {
            return json.readValue(raw, Entry.class);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }
}
