package com.wms.task.service;

import com.wms.task.domain.TaskType;
import com.wms.task.domain.WarehouseTask;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Cluster picking (design doc 8.29): every pick of a CLUSTER wave goes on one cart, so the wave's tasks belong to
 * one picker. Taking, assigning or giving back one of them does the same to the others still open.
 */
public final class TaskCarts {

    /** SQL: the CLUSTER wave of the top-level PICK task aliased t (null when not in one). */
    static final String WAVE_OF = waveOf("t");

    /** SQL: the CLUSTER wave of the top-level PICK task with this alias. */
    static String waveOf(String alias) {
        return """
                (select w.id from waves w where w.pick_method = 'CLUSTER' and w.id =
                   case when %1$s.ref_type = 'WAVE' then %1$s.ref_id
                        when %1$s.ref_type = 'OUTBOUND_ORDER' then (select o.wave_id from outbound_orders o where o.id = %1$s.ref_id) end)"""
                .formatted(alias);
    }

    /** SQL condition on t: not part of a cart another user is already working. */
    static String notOthersCart(String userParam) {
        return " and not exists (select 1 from tasks x where x.status in ('ASSIGNED', 'IN_PROGRESS') and x.assigned_to <> " + userParam
                + " and x.task_type = 'PICK' and x.parent_task_id is null and " + waveOf("x") + " = " + WAVE_OF + ")";
    }

    private TaskCarts() {
    }

    public static Long clusterWave(JdbcTemplate jdbc, WarehouseTask task) {
        if (task.getTaskType() != TaskType.PICK || task.getParentTaskId() != null) {
            return null;
        }
        List<Long> ids = jdbc.queryForList("select " + WAVE_OF + " from tasks t where t.id = ?", Long.class, task.getId());
        return ids.isEmpty() ? null : ids.get(0);
    }

    /**
     * Gives the other open tasks of the task's cluster wave to the same user (or back to the queue: null). Taking
     * a task moves only the queued ones; a manager assigning the cart (takeAssigned) moves it all.
     */
    static void follow(JdbcTemplate jdbc, WarehouseTask task, Long userId, boolean takeAssigned) {
        Long wave = clusterWave(jdbc, task);
        if (wave == null) {
            return;
        }
        jdbc.update("""
                update tasks t set assigned_to = ?, status = ?, version = version + 1, updated_at = now()
                where t.id <> ? and t.task_type = 'PICK' and t.parent_task_id is null
                  and t.status in ('PENDING'""" + (takeAssigned ? ", 'ASSIGNED'" : "") + ") and " + WAVE_OF + " = ?",
                userId, userId == null ? "PENDING" : "ASSIGNED", task.getId(), wave);
    }
}
