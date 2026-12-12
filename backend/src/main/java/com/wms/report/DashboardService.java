package com.wms.report;

import com.wms.auth.service.CurrentUser;
import com.wms.inventory.service.StockAlertService;
import com.wms.inventory.service.StockAlertService.AlertType;
import com.wms.inventory.web.CountDtos.StockAlert;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Dashboard figures of one warehouse (RPT-01): what is waiting now, today's flow and a 14-day trend. */
@Service
@Transactional(readOnly = true)
public class DashboardService {

    public record Stock(long skus, BigDecimal onHand, BigDecimal available) {
    }

    public record Occupancy(long used, long total, BigDecimal percent) {
    }

    public record Inbound(long openOrders, long expectedToday, long openReceipts, long qcPending, BigDecimal receivedToday) {
    }

    public record Outbound(Map<String, Long> byStatus, long dueToday, long overdue, long shippedToday) {
    }

    public record Alerts(long lowStock, long expiring, long expired, int expiringDays) {
    }

    public record Control(long countsOpen, long adjustmentsPending, long returnsOpen) {
    }

    public record DayFlow(LocalDate date, BigDecimal in, BigDecimal out) {
    }

    public record Summary(LocalDate today, Stock stock, Occupancy occupancy, Inbound inbound, Outbound outbound,
                          Map<String, Long> openTasks, Alerts alerts, Control control, List<DayFlow> trend) {
    }

    private static final List<String> OPEN_OUTBOUND = List.of("CONFIRMED", "ALLOCATED", "PICKING", "PICKED", "PACKED");
    private static final List<String> TASK_TYPES = List.of("PUTAWAY", "PICK", "REPLENISH", "MOVE", "COUNT");

    private final JdbcTemplate jdbc;
    private final StockAlertService alerts;

    public DashboardService(JdbcTemplate jdbc, StockAlertService alerts) {
        this.jdbc = jdbc;
        this.alerts = alerts;
    }

    public Summary summary(Long wh) {
        CurrentUser.requireWarehouse(wh);
        LocalDate today = LocalDate.now(ReportService.BUSINESS_ZONE);
        Timestamp dayStart = Timestamp.from(today.atStartOfDay(ReportService.BUSINESS_ZONE).toInstant());

        Stock stock = jdbc.queryForObject("""
                select count(distinct product_id) filter (where qty_on_hand > 0), coalesce(sum(qty_on_hand), 0),
                       coalesce(sum(qty_on_hand - qty_reserved) filter (where status = 'AVAILABLE'), 0)
                from inventory_balances where warehouse_id = ?""",
                (rs, i) -> new Stock(rs.getLong(1), rs.getBigDecimal(2), rs.getBigDecimal(3)), wh);

        // Storage space: every bin outside the transit zones; a bin is used when anything is on hand in it
        Occupancy occupancy = jdbc.queryForObject("""
                select count(*) filter (where exists (select 1 from inventory_balances b where b.location_id = l.id and b.qty_on_hand > 0)),
                       count(*)
                from locations l join zones z on z.id = l.zone_id
                where l.warehouse_id = ? and l.location_type <> 'DOCK' and z.zone_type not in ('RECEIVING', 'STAGING', 'SHIPPING')""",
                (rs, i) -> new Occupancy(rs.getLong(1), rs.getLong(2), rs.getLong(2) == 0 ? null
                        : BigDecimal.valueOf(rs.getLong(1) * 100).divide(BigDecimal.valueOf(rs.getLong(2)), 1, RoundingMode.HALF_UP)), wh);

        Inbound inbound = new Inbound(
                count("select count(*) from inbound_orders where warehouse_id = ? and status in ('CONFIRMED', 'RECEIVING')", wh),
                count("select count(*) from inbound_orders where warehouse_id = ? and status in ('CONFIRMED', 'RECEIVING') and expected_date = ?", wh, today),
                count("select count(*) from receipts where warehouse_id = ? and status = 'IN_PROGRESS'", wh),
                count("select count(*) from receipt_lines rl join receipts r on r.id = rl.receipt_id where r.warehouse_id = ? and rl.qc_status = 'PENDING'", wh),
                jdbc.queryForObject("""
                        select coalesce(sum(qty), 0) from inventory_transactions
                        where warehouse_id = ? and txn_type = 'RECEIPT' and performed_at >= ?""", BigDecimal.class, wh, dayStart));

        Map<String, Long> byStatus = new LinkedHashMap<>();
        OPEN_OUTBOUND.forEach(s -> byStatus.put(s, 0L));
        jdbc.query("select status, count(*) from outbound_orders where warehouse_id = ? and status in ('CONFIRMED', 'ALLOCATED', 'PICKING', 'PICKED', 'PACKED') group by status",
                rs -> {
                    byStatus.put(rs.getString(1), rs.getLong(2));
                }, wh);
        String open = "warehouse_id = ? and status in ('CONFIRMED', 'ALLOCATED', 'PICKING', 'PICKED', 'PACKED')";
        Outbound outbound = new Outbound(byStatus,
                count("select count(*) from outbound_orders where " + open + " and required_date = ?", wh, today),
                count("select count(*) from outbound_orders where " + open + " and required_date < ?", wh, today),
                count("""
                        select count(distinct k.outbound_order_id) from packages k join shipments s on s.id = k.shipment_id
                        where s.warehouse_id = ? and s.shipped_at >= ?""", wh, dayStart));

        Map<String, Long> tasks = new LinkedHashMap<>();
        TASK_TYPES.forEach(t -> tasks.put(t, 0L));
        jdbc.query("select task_type, count(*) from tasks where warehouse_id = ? and status in ('PENDING', 'ASSIGNED', 'IN_PROGRESS') group by task_type",
                rs -> {
                    tasks.put(rs.getString(1), rs.getLong(2));
                }, wh);

        int expiringDays = alerts.expiringDays(wh);
        List<StockAlert> expiring = alerts.alerts(wh, AlertType.EXPIRING, expiringDays);
        long expired = expiring.stream().filter(a -> a.daysLeft() != null && a.daysLeft() < 0).count();
        Alerts al = new Alerts(alerts.alerts(wh, AlertType.LOW_STOCK, null).size(), expiring.size() - expired, expired, expiringDays);

        Control control = new Control(
                count("select count(*) from cycle_counts where warehouse_id = ? and status in ('IN_PROGRESS', 'REVIEW')", wh),
                count("select count(*) from stock_adjustments where warehouse_id = ? and status = 'PENDING_APPROVAL'", wh),
                count("select count(*) from return_orders where warehouse_id = ? and status in ('REQUESTED', 'RECEIVING', 'RECEIVED', 'INSPECTED')", wh));

        // Goods into the warehouse (receipts, returns) and out of it (shipments) per business day
        List<DayFlow> trend = jdbc.query("""
                select d::date,
                       coalesce(sum(x.qty) filter (where x.txn_type in ('RECEIPT', 'RETURN')), 0),
                       coalesce(sum(x.qty) filter (where x.txn_type = 'SHIP'), 0)
                from generate_series(?::date - 13, ?::date, interval '1 day') d
                left join inventory_transactions x on x.warehouse_id = ?
                     and (x.performed_at at time zone 'Asia/Ho_Chi_Minh')::date = d::date
                     and x.txn_type in ('RECEIPT', 'RETURN', 'SHIP')
                group by d order by d""", (rs, i) -> new DayFlow(rs.getObject(1, LocalDate.class), rs.getBigDecimal(2), rs.getBigDecimal(3)),
                today, today, wh);

        return new Summary(today, stock, occupancy, inbound, outbound, tasks, al, control, trend);
    }

    private long count(String sql, Object... args) {
        Long n = jdbc.queryForObject(sql, Long.class, args);
        return n == null ? 0 : n;
    }
}
