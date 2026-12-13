package com.wms.task.web;

import com.wms.task.domain.WarehouseTask;
import com.wms.task.web.TaskDtos.TaskView;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Builds TaskView rows with product, lot, location and user names, one query per kind for a whole page. */
@Component
public class TaskViews {

    private final JdbcTemplate jdbc;

    private final com.wms.system.service.SettingsService settings;

    public TaskViews(JdbcTemplate jdbc, com.wms.system.service.SettingsService settings) {
        this.jdbc = jdbc;
        this.settings = settings;
    }

    public TaskView of(WarehouseTask t) {
        return of(List.of(t)).get(0);
    }

    public List<TaskView> of(List<WarehouseTask> tasks) {
        Map<Long, String[]> products = lookup(tasks.stream().map(WarehouseTask::getProductId),
                "select p.id, p.sku, p.name, u.code, p.track_serial::text from products p join uoms u on u.id = p.base_uom_id where p.id in (%s)", 4);
        Map<Long, String[]> lots = lookup(tasks.stream().map(WarehouseTask::getLotId),
                "select id, lot_no, expiry_date::text from lots where id in (%s)", 2);
        Map<Long, String[]> locs = lookup(tasks.stream().flatMap(t -> java.util.stream.Stream.of(t.getFromLocationId(), t.getToLocationId())),
                "select id, code from locations where id in (%s)", 1);
        Map<Long, String[]> users = lookup(tasks.stream().map(WarehouseTask::getAssignedTo),
                "select id, coalesce(full_name, username) from users where id in (%s)", 1);
        Map<Long, String[]> lpnNos = lookup(tasks.stream().map(WarehouseTask::getLpnId), "select id, lpn_no from lpns where id in (%s)", 1);
        Map<Long, Integer> batch = new HashMap<>();
        List<Long> ids = tasks.stream().map(WarehouseTask::getId).toList();
        if (!ids.isEmpty()) {
            jdbc.query(String.format("""
                    select parent_task_id, count(distinct ref_id) from tasks
                    where parent_task_id in (%s) and status <> 'CANCELLED' group by parent_task_id""",
                    ids.stream().map(String::valueOf).collect(Collectors.joining(","))),
                    rs -> { batch.put(rs.getLong(1), rs.getInt(2)); });
        }
        String[] none = new String[4];
        // Serial-tracked picks ask for one serial per unit while the warehouse captures serials at picking
        Map<Long, Boolean> serialAtPick = new HashMap<>();
        return tasks.stream().map(t -> {
            String[] p = products.getOrDefault(t.getProductId(), none);
            String[] l = lots.getOrDefault(t.getLotId(), none);
            return new TaskView(t.getId(), t.getTaskNo(), t.getWarehouseId(), t.getTaskType(), t.getStatus(),
                    t.getPriority(), t.getProductId(), p[0], p[1], p[2], t.getLotId(), l[0],
                    l[1] == null ? null : LocalDate.parse(l[1]), t.getStockStatus(), t.getFromLocationId(),
                    locs.getOrDefault(t.getFromLocationId(), none)[0], t.getToLocationId(),
                    locs.getOrDefault(t.getToLocationId(), none)[0], t.getQty(), t.getDoneQty(), t.getRefType(),
                    t.getRefId(), t.getAssignedTo(), users.getOrDefault(t.getAssignedTo(), none)[0], t.getStartedAt(),
                    t.getCompletedAt(), t.getVersion(), t.getParentTaskId(), batch.get(t.getId()), t.getLpnId(),
                    lpnNos.getOrDefault(t.getLpnId(), none)[0],
                    t.getTaskType() == com.wms.task.domain.TaskType.PICK && "true".equals(p[3])
                            && serialAtPick.computeIfAbsent(t.getWarehouseId(),
                                    w -> settings.flag(com.wms.system.service.SettingsService.OUT_SERIAL_AT_PICK, w, true)),
                    cartPuts(t));
        }).toList();
    }

    /** Slots of a pick in a CLUSTER wave: its order's, or those of the orders of a batch pick; null otherwise. */
    private List<TaskDtos.CartPut> cartPuts(WarehouseTask t) {
        if (com.wms.task.service.TaskCarts.clusterWave(jdbc, t) == null) {
            return null;
        }
        return jdbc.query("""
                select o.sort_slot, o.id, o.order_no, c.qty, c.done_qty from tasks c join outbound_orders o on o.id = c.ref_id
                where c.ref_type = 'OUTBOUND_ORDER' and c.status <> 'CANCELLED' and (c.parent_task_id = ? or (c.id = ? and c.parent_task_id is null))
                order by o.sort_slot, c.id""", (rs, i) -> new TaskDtos.CartPut((Integer) rs.getObject(1), rs.getLong(2), rs.getString(3),
                rs.getBigDecimal(4), rs.getBigDecimal(5)), t.getId(), t.getId());
    }

    private Map<Long, String[]> lookup(java.util.stream.Stream<Long> ids, String sql, int columns) {
        List<Long> distinct = ids.filter(Objects::nonNull).distinct().toList();
        Map<Long, String[]> out = new HashMap<>();
        if (distinct.isEmpty()) {
            return out;
        }
        String in = distinct.stream().map(String::valueOf).collect(Collectors.joining(","));
        jdbc.query(String.format(sql, in), rs -> {
            String[] v = new String[columns];
            for (int i = 0; i < columns; i++) {
                v[i] = rs.getString(i + 2);
            }
            out.put(rs.getLong(1), v);
        });
        return out;
    }
}
