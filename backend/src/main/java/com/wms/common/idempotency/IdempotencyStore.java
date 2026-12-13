package com.wms.common.idempotency;

import java.time.Duration;

/** Storage of Idempotency-Key state (design doc 8.15). Redis in production, memory in tests. */
public interface IdempotencyStore {

    /** What is stored under a key: IN_PROGRESS while the first request runs, then the saved response. */
    record Entry(String state, String fingerprint, int status, String contentType, String location, String body) {
        public static final String IN_PROGRESS = "IN_PROGRESS";
        public static final String DONE = "DONE";

        static Entry inProgress(String fingerprint) {
            return new Entry(IN_PROGRESS, fingerprint, 0, null, null, null);
        }
    }

    /** Atomically claims the key (SET NX). Returns null when claimed, otherwise the entry already there. */
    Entry claim(String key, Entry inProgress, Duration ttl);

    void save(String key, Entry done, Duration ttl);

    void remove(String key);
}
