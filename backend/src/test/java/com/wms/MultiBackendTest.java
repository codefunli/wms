package com.wms;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.wms.common.jobs.JobLock;
import com.wms.realtime.RealtimeBus;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.messaging.simp.SimpMessagingTemplate;

/** Several backends at once (design doc 8.30): clock-driven jobs run on one of them, realtime reaches all. */
@IntegrationTest
class MultiBackendTest {

    @Autowired
    JobLock lock;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    ObjectMapper json;

    @Test
    void aScheduledJobRunsOnOneBackendOnly() {
        String job = "test-" + System.nanoTime();
        AtomicInteger runs = new AtomicInteger();
        Duration minute = Duration.ofMinutes(1);
        // Backend A takes it; B fires the same cron a moment later and skips
        assertThat(lock.runOnce(job, minute, Duration.ofMinutes(10), "A", runs::incrementAndGet)).isTrue();
        assertThat(lock.runOnce(job, minute, Duration.ofMinutes(10), "B", runs::incrementAndGet)).isFalse();
        assertThat(runs).hasValue(1);
        assertThat(jdbc.queryForObject("select locked_by from scheduled_locks where name = ?", String.class, job)).isEqualTo("A");

        // Once the minimum hold is over the next run may go anywhere
        jdbc.update("update scheduled_locks set locked_until = now() - interval '1 second' where name = ?", job);
        assertThat(lock.runOnce(job, Duration.ZERO, Duration.ofMinutes(10), "B", runs::incrementAndGet)).isTrue();
        assertThat(runs).hasValue(2);

        // A backend that died mid-run holds the job only until atMost
        jdbc.update("update scheduled_locks set locked_until = now() + interval '1 hour', locked_by = 'dead' where name = ?", job);
        assertThat(lock.runOnce(job, Duration.ZERO, Duration.ofMinutes(10), "A", runs::incrementAndGet)).isFalse();
        jdbc.update("update scheduled_locks set locked_until = now() - interval '1 second' where name = ?", job);
        // A failing job still lets go (after its minimum hold)
        assertThatThrownBy(() -> lock.runOnce(job, Duration.ZERO, Duration.ofMinutes(10), "A", () -> {
            throw new IllegalStateException("boom");
        })).isInstanceOf(IllegalStateException.class);
        assertThat(lock.runOnce(job, Duration.ZERO, Duration.ofMinutes(10), "B", runs::incrementAndGet)).isTrue();
        assertThat(runs).hasValue(3);
    }

    @Test
    void realtimeMessagesGoThroughRedisToEveryBackend() throws Exception {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        SimpMessagingTemplate here = mock(SimpMessagingTemplate.class);
        SimpMessagingTemplate there = mock(SimpMessagingTemplate.class);
        RealtimeBus.Redis a = new RealtimeBus.Redis(redis, json, here);
        RealtimeBus.Redis b = new RealtimeBus.Redis(redis, json, there);

        a.publish("/queue/notifications", "42", Map.of("code", "TASK_ASSIGNED", "id", 7));
        ArgumentCaptor<String> sent = ArgumentCaptor.forClass(String.class);
        verify(redis).convertAndSend(eq(RealtimeBus.Redis.CHANNEL), sent.capture());
        // Every backend listening on the channel delivers it to its own sockets
        b.onMessage(sent.getValue().getBytes(StandardCharsets.UTF_8));
        ArgumentCaptor<Object> payload = ArgumentCaptor.forClass(Object.class);
        verify(there).convertAndSendToUser(eq("42"), eq("/queue/notifications"), payload.capture());
        assertThat(((JsonNode) payload.getValue()).get("code").asText()).isEqualTo("TASK_ASSIGNED");

        b.onMessage(json.writeValueAsBytes(Map.of("d", "/topic/warehouses/1/tasks", "p", Map.of("type", "TASKS_CHANGED"))));
        verify(there).convertAndSend(eq("/topic/warehouses/1/tasks"), any(Object.class));

        // Redis down: the browsers connected to this backend still get it
        doThrow(new IllegalStateException("redis down")).when(redis).convertAndSend(eq(RealtimeBus.Redis.CHANNEL), any(String.class));
        a.publish("/topic/warehouses/1/alerts", null, Map.of("type", "ALERTS"));
        verify(here).convertAndSend(eq("/topic/warehouses/1/alerts"), any(Object.class));
    }
}
