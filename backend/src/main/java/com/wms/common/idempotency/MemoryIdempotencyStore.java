package com.wms.common.idempotency;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ConcurrentHashMap;

/** Single-instance store for tests and local runs without Redis. */
public class MemoryIdempotencyStore implements IdempotencyStore {

    private record Slot(Entry entry, Instant expires) {
    }

    private final ConcurrentHashMap<String, Slot> map = new ConcurrentHashMap<>();

    @Override
    public Entry claim(String key, Entry inProgress, Duration ttl) {
        Instant now = Instant.now();
        Slot fresh = new Slot(inProgress, now.plus(ttl));
        Slot result = map.compute(key, (k, old) -> old == null || old.expires().isBefore(now) ? fresh : old);
        return result == fresh ? null : result.entry();
    }

    @Override
    public void save(String key, Entry done, Duration ttl) {
        map.put(key, new Slot(done, Instant.now().plus(ttl)));
    }

    @Override
    public void remove(String key) {
        map.remove(key);
    }
}
