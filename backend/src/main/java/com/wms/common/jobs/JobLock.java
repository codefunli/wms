package com.wms.common.jobs;

import java.lang.management.ManagementFactory;
import java.time.Duration;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Runs a scheduled job on one backend only when several run (design doc 8.30). Every backend fires the same cron;
 * the first to take the job's row in scheduled_locks runs it, the others skip. The row stays taken for at least
 * atLeast (so a backend whose clock is a little late does not run it again) and at most atMost (a backend that dies
 * mid-run does not block the job for ever).
 */
@Component
public class JobLock {

    private static final Logger log = LoggerFactory.getLogger(JobLock.class);

    private final JdbcTemplate jdbc;
    private final String instance;

    public JobLock(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        this.instance = ManagementFactory.getRuntimeMXBean().getName() + "/" + UUID.randomUUID().toString().substring(0, 8);
    }

    /** Runs the job if no other backend holds it; returns whether it ran here. */
    public boolean runOnce(String name, Duration atLeast, Duration atMost, Runnable job) {
        return runOnce(name, atLeast, atMost, instance, job);
    }

    /** Same, naming the backend (tests run two "backends" in one process). */
    public boolean runOnce(String name, Duration atLeast, Duration atMost, String by, Runnable job) {
        int taken = jdbc.update("""
                insert into scheduled_locks (name, locked_until, locked_at, locked_by)
                values (?, now() + make_interval(secs => ?), now(), ?)
                on conflict (name) do update set locked_until = excluded.locked_until, locked_at = excluded.locked_at,
                  locked_by = excluded.locked_by
                where scheduled_locks.locked_until <= now()""", name, atMost.toSeconds(), by);
        if (taken == 0) {
            log.debug("Job {} skipped: another backend runs it", name);
            return false;
        }
        try {
            job.run();
        } finally {
            jdbc.update("""
                    update scheduled_locks set locked_until = greatest(now(), locked_at + make_interval(secs => ?))
                    where name = ? and locked_by = ?""", atLeast.toSeconds(), name, by);
        }
        return true;
    }
}
