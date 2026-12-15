package com.wms.report;

import com.wms.auth.service.CurrentUser;
import com.wms.common.error.ApiException;
import com.wms.common.error.ErrorCode;
import com.wms.common.i18n.Messages;
import com.wms.inventory.service.StockAlertService;
import com.wms.inventory.service.StockAlertService.AlertType;
import com.wms.inventory.web.CountDtos.StockAlert;
import com.wms.masterdata.domain.Warehouse;
import com.wms.masterdata.repository.WarehouseRepository;
import com.wms.report.ReportResult.Column;
import com.wms.report.ReportResult.ColumnType;
import com.wms.report.ReportResult.SummaryItem;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Reports of design doc 8.18 (RPT-02 … RPT-04). Every report is one SQL over the ledger or the documents of a
 * warehouse and a period [fromDate, toDate] in business time; the result is a translated table (ReportResult).
 */
@Service
@Transactional(readOnly = true)
public class ReportService {

    /** Day boundaries of a period follow the warehouse's business time zone. */
    public static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final BigDecimal HUNDRED = new BigDecimal("100");

    /** Report codes, as used in /reports/{code}. */
    public static final List<String> CODES = List.of("stock-movement", "abc", "expiring", "slow-moving",
            "inventory-accuracy", "on-time-shipping", "productivity");

    /** ownerId: only that owner's goods and orders (stock movement, ABC, expiring, slow moving, on-time shipping). */
    public record Params(Long warehouseId, LocalDate fromDate, LocalDate toDate, String groupBy, Integer days, Long ownerId) {
    }

    private final JdbcTemplate jdbc;
    private final Messages messages;
    private final StockAlertService alerts;
    private final WarehouseRepository warehouses;

    public ReportService(JdbcTemplate jdbc, Messages messages, StockAlertService alerts, WarehouseRepository warehouses) {
        this.jdbc = jdbc;
        this.messages = messages;
        this.alerts = alerts;
        this.warehouses = warehouses;
    }

    public ReportResult run(String code, Params in) {
        CurrentUser.requireWarehouse(in.warehouseId());
        LocalDate to = in.toDate() != null ? in.toDate() : LocalDate.now(BUSINESS_ZONE);
        LocalDate from = in.fromDate() != null ? in.fromDate() : to.minusDays(29);
        if (from.isAfter(to)) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("report.badPeriod"));
        }
        Params p = new Params(in.warehouseId(), from, to, in.groupBy(), in.days(), in.ownerId());
        return switch (code) {
            case "stock-movement" -> "category".equals(p.groupBy()) ? movementByCategory(p) : movementByProduct(p);
            case "abc" -> abc(p);
            case "expiring" -> expiring(p);
            case "slow-moving" -> slowMoving(p);
            case "inventory-accuracy" -> accuracy(p);
            case "on-time-shipping" -> onTime(p);
            case "productivity" -> productivity(p);
            default -> throw ApiException.notFound("report", code);
        };
    }

    // ---------- RPT-02 stock movement

    /**
     * Opening, flows in and out of the warehouse and closing per product. Only ledger lines that cross the warehouse
     * boundary count (no from location: in; no to location: out); moves, picks and status changes stay inside.
     */
    private static final String MOVEMENT = """
            with t as (
              select x.product_id, x.txn_type, x.performed_at,
                     case when x.from_location_id is null and x.to_location_id is not null then x.qty
                          when x.to_location_id is null and x.from_location_id is not null then -x.qty else 0 end net
              from inventory_transactions x
              where x.warehouse_id = ? and x.performed_at < ?
            ), m as (
              select product_id,
                     coalesce(sum(net) filter (where performed_at < ?), 0) opening,
                     coalesce(sum(net) filter (where performed_at >= ? and txn_type = 'RECEIPT'), 0) received,
                     coalesce(sum(net) filter (where performed_at >= ? and txn_type = 'RETURN'), 0) returned,
                     coalesce(sum(net) filter (where performed_at >= ? and txn_type = 'ADJUST_IN'), 0) adjusted_in,
                     coalesce(-sum(net) filter (where performed_at >= ? and txn_type = 'SHIP'), 0) shipped,
                     coalesce(-sum(net) filter (where performed_at >= ? and txn_type = 'ADJUST_OUT'), 0) adjusted_out,
                     coalesce(sum(net), 0) closing,
                     count(*) filter (where performed_at >= ? and net <> 0) moves
              from t group by product_id
            )
            """;

    private Object[] movementArgs(Params p) {
        Timestamp from = start(p.fromDate());
        return new Object[]{p.warehouseId(), start(p.toDate().plusDays(1)), from, from, from, from, from, from, from};
    }

    private ReportResult movementByProduct(Params p) {
        List<Column> cols = columns("sku:CODE", "productName:TEXT", "category:TEXT", "uom:CODE", "opening:QTY", "received:QTY",
                "returned:QTY", "adjustedIn:QTY", "shipped:QTY", "adjustedOut:QTY", "closing:QTY");
        List<List<Object>> rows = jdbc.query(MOVEMENT + """
                select p.sku, p.name, c.name, u.code, m.opening, m.received, m.returned, m.adjusted_in, m.shipped,
                       m.adjusted_out, m.closing, ow.code
                from m join products p on p.id = m.product_id
                join owners ow on ow.id = p.owner_id
                left join categories c on c.id = p.category_id
                left join uoms u on u.id = p.base_uom_id
                where (m.opening <> 0 or m.closing <> 0 or m.moves > 0) and (?::bigint is null or p.owner_id = ?)
                order by p.sku, ow.code""", (rs, i) -> row(rs, 12), concat(movementArgs(p), p.ownerId(), p.ownerId()));
        return withOwner(p, result("stock-movement", p, true, cols, rows, movementSummary(rows, 4)));
    }

    private ReportResult movementByCategory(Params p) {
        List<Column> cols = columns("category:TEXT", "products:INT", "opening:QTY", "received:QTY", "returned:QTY",
                "adjustedIn:QTY", "shipped:QTY", "adjustedOut:QTY", "closing:QTY");
        String none = messages.get("report.noCategory");
        List<List<Object>> rows = jdbc.query(MOVEMENT + """
                select coalesce(c.name, ?), count(*), sum(m.opening), sum(m.received), sum(m.returned), sum(m.adjusted_in),
                       sum(m.shipped), sum(m.adjusted_out), sum(m.closing)
                from m join products p on p.id = m.product_id
                left join categories c on c.id = p.category_id
                where (m.opening <> 0 or m.closing <> 0 or m.moves > 0) and (?::bigint is null or p.owner_id = ?)
                group by c.name order by c.name nulls last""", (rs, i) -> row(rs, 9), concat(movementArgs(p), none, p.ownerId(), p.ownerId()));
        return result("stock-movement", p, true, cols, rows, movementSummary(rows, 2));
    }

    /** Totals of the quantity columns, starting at column index first (opening). */
    private List<SummaryItem> movementSummary(List<List<Object>> rows, int first) {
        String[] keys = {"opening", "received", "returned", "adjustedIn", "shipped", "adjustedOut", "closing"};
        List<SummaryItem> out = new ArrayList<>();
        for (int k = 0; k < keys.length; k++) {
            int col = first + k;
            BigDecimal sum = rows.stream().map(r -> (BigDecimal) r.get(col)).reduce(BigDecimal.ZERO, BigDecimal::add);
            out.add(new SummaryItem(keys[k], col(keys[k]), sum, ColumnType.QTY));
        }
        return out;
    }

    // ---------- RPT-03 stock analysis

    private ReportResult abc(Params p) {
        List<Column> cols = columns("sku:CODE", "productName:TEXT", "pickLines:INT", "pickQty:QTY", "cumulativePercent:PERCENT",
                "calculatedClass:CODE", "overrideClass:CODE", "abcClass:CODE");
        List<List<Object>> rows = jdbc.query("""
                select p.sku, p.name, a.pick_lines, a.pick_qty, a.cumulative_percent, a.abc_class, a.override_class,
                       coalesce(a.override_class, a.abc_class), ow.code
                from product_abc a join products p on p.id = a.product_id join owners ow on ow.id = p.owner_id
                where a.warehouse_id = ? and (?::bigint is null or p.owner_id = ?)
                order by a.pick_lines desc, p.sku, ow.code""", (rs, i) -> row(rs, 9), p.warehouseId(), p.ownerId(), p.ownerId());
        List<SummaryItem> summary = new ArrayList<>();
        for (String c : List.of("A", "B", "C")) {
            long n = rows.stream().filter(r -> c.equals(String.valueOf(r.get(7)).trim())).count();
            summary.add(new SummaryItem("class" + c, messages.get("enum." + c), n, ColumnType.INT));
        }
        return withOwner(p, result("abc", p, false, cols, rows, summary));
    }

    private ReportResult expiring(Params p) {
        int days = p.days() != null ? p.days() : alerts.expiringDays(p.warehouseId());
        List<Column> cols = columns("sku:CODE", "productName:TEXT", "lotNo:CODE", "expiryDate:DATE", "daysLeft:INT", "qty:QTY");
        List<StockAlert> list = owned(p, alerts.alerts(p.warehouseId(), AlertType.EXPIRING, days));
        Map<Long, String> owners = ownerCodes(list);
        List<List<Object>> rows = list.stream().map(a -> Arrays.<Object>asList(a.sku(), a.productName(), a.lotNo(), a.expiryDate(),
                a.daysLeft(), a.qty(), owners.get(a.productId()))).toList();
        long expired = rows.stream().filter(r -> r.get(4) != null && (Integer) r.get(4) < 0).count();
        return withOwner(p, result("expiring", p, false, cols, rows, List.of(
                new SummaryItem("days", col("days"), days, ColumnType.INT),
                new SummaryItem("lots", col("lots"), rows.size(), ColumnType.INT),
                new SummaryItem("expired", col("expired"), expired, ColumnType.INT))));
    }

    private ReportResult slowMoving(Params p) {
        int days = p.days() != null ? p.days() : alerts.slowMovingDays(p.warehouseId());
        LocalDate today = LocalDate.now(BUSINESS_ZONE);
        List<Column> cols = columns("sku:CODE", "productName:TEXT", "qty:QTY", "lastPickAt:DATE", "daysIdle:INT");
        List<StockAlert> list = owned(p, alerts.alerts(p.warehouseId(), AlertType.SLOW_MOVING, days));
        Map<Long, String> owners = ownerCodes(list);
        List<List<Object>> rows = list.stream().map(a -> {
            LocalDate last = a.lastPickAt() == null ? null : a.lastPickAt().atZone(BUSINESS_ZONE).toLocalDate();
            Object idle = last == null ? null : (int) java.time.temporal.ChronoUnit.DAYS.between(last, today);
            return Arrays.<Object>asList(a.sku(), a.productName(), a.qty(), last, idle, owners.get(a.productId()));
        }).toList();
        return withOwner(p, result("slow-moving", p, false, cols, rows, List.of(
                new SummaryItem("days", col("days"), days, ColumnType.INT),
                new SummaryItem("products", col("products"), rows.size(), ColumnType.INT))));
    }

    // ---------- RPT-04 performance

    /** Per completed count: share of lines found exactly as booked, and quantity accuracy 1 − Σ|diff| / Σ booked. */
    private ReportResult accuracy(Params p) {
        List<Column> cols = columns("countNo:CODE", "countType:TEXT", "completedAt:DATETIME", "lines:INT", "exactLines:INT",
                "lineAccuracy:PERCENT", "systemQty:QTY", "absDiffQty:QTY", "qtyAccuracy:PERCENT");
        List<long[]> totals = new ArrayList<>();
        BigDecimal[] qty = {BigDecimal.ZERO, BigDecimal.ZERO};
        List<List<Object>> rows = jdbc.query("""
                select c.count_no, c.count_type, c.completed_at, count(l.id),
                       count(l.id) filter (where coalesce(l.diff_qty, 0) = 0),
                       coalesce(sum(l.system_qty), 0), coalesce(sum(abs(l.diff_qty)), 0)
                from cycle_counts c join cycle_count_lines l on l.cycle_count_id = c.id
                where c.warehouse_id = ? and c.status = 'COMPLETED' and c.completed_at >= ? and c.completed_at < ?
                group by c.id order by c.completed_at""", (rs, i) -> {
            long lines = rs.getLong(4);
            long exact = rs.getLong(5);
            BigDecimal sys = rs.getBigDecimal(6);
            BigDecimal diff = rs.getBigDecimal(7);
            totals.add(new long[]{lines, exact});
            qty[0] = qty[0].add(sys);
            qty[1] = qty[1].add(diff);
            return Arrays.<Object>asList(rs.getString(1), messages.get("enum." + rs.getString(2)), instant(rs.getTimestamp(3)),
                    lines, exact, pct(BigDecimal.valueOf(exact), BigDecimal.valueOf(lines)), sys, diff, qtyAccuracy(sys, diff));
        }, p.warehouseId(), start(p.fromDate()), start(p.toDate().plusDays(1)));
        long lines = totals.stream().mapToLong(t -> t[0]).sum();
        long exact = totals.stream().mapToLong(t -> t[1]).sum();
        return result("inventory-accuracy", p, true, cols, rows, List.of(
                new SummaryItem("counts", col("counts"), rows.size(), ColumnType.INT),
                new SummaryItem("lines", col("lines"), lines, ColumnType.INT),
                new SummaryItem("lineAccuracy", col("lineAccuracy"), pct(BigDecimal.valueOf(exact), BigDecimal.valueOf(lines)), ColumnType.PERCENT),
                new SummaryItem("qtyAccuracy", col("qtyAccuracy"), qtyAccuracy(qty[0], qty[1]), ColumnType.PERCENT)));
    }

    /**
     * Orders shipped in the period by customer: on time when the shipping day (business time) is on or before the
     * required date; orders without a required date are not counted either way. Fill rate = shipped / ordered.
     */
    private ReportResult onTime(Params p) {
        List<Column> cols = columns("customer:TEXT", "orders:INT", "withDueDate:INT", "onTime:INT", "late:INT",
                "onTimePercent:PERCENT", "orderedQty:QTY", "shippedQty:QTY", "fillRate:PERCENT");
        String none = messages.get("report.noCustomer");
        long[] t = new long[3];
        BigDecimal[] q = {BigDecimal.ZERO, BigDecimal.ZERO};
        List<List<Object>> rows = jdbc.query("""
                with o as (
                  select o.id, o.customer_id, o.owner_id, o.required_date,
                         (select max(s.shipped_at) from packages k join shipments s on s.id = k.shipment_id
                          where k.outbound_order_id = o.id and s.shipped_at is not null) shipped_at,
                         -- ordered_qty is in the unit chosen on the order; shipped_qty is in base units
                         (select coalesce(sum(l.ordered_qty * coalesce(pu.conversion_factor, 1)), 0) from outbound_order_lines l
                          left join product_uoms pu on pu.product_id = l.product_id and pu.uom_id = l.uom_id
                          where l.outbound_order_id = o.id) ordered,
                         (select coalesce(sum(shipped_qty), 0) from outbound_order_lines where outbound_order_id = o.id) shipped
                  from outbound_orders o where o.warehouse_id = ? and o.status = 'SHIPPED'
                    and (?::bigint is null or o.owner_id = ?)
                )
                select coalesce(c.name, ?), count(*), count(*) filter (where o.required_date is not null),
                       count(*) filter (where o.required_date is not null
                                        and (o.shipped_at at time zone 'Asia/Ho_Chi_Minh')::date <= o.required_date),
                       sum(o.ordered), sum(o.shipped), ow.code
                from o left join partners c on c.id = o.customer_id join owners ow on ow.id = o.owner_id
                where o.shipped_at >= ? and o.shipped_at < ?
                group by c.name, ow.code order by count(*) desc, c.name, ow.code""", (rs, i) -> {
            long orders = rs.getLong(2);
            long due = rs.getLong(3);
            long onTime = rs.getLong(4);
            t[0] += orders;
            t[1] += due;
            t[2] += onTime;
            q[0] = q[0].add(rs.getBigDecimal(5));
            q[1] = q[1].add(rs.getBigDecimal(6));
            return Arrays.<Object>asList(rs.getString(1), orders, due, onTime, due - onTime,
                    pct(BigDecimal.valueOf(onTime), BigDecimal.valueOf(due)), rs.getBigDecimal(5), rs.getBigDecimal(6),
                    pct(rs.getBigDecimal(6), rs.getBigDecimal(5)), rs.getString(7));
        }, p.warehouseId(), p.ownerId(), p.ownerId(), none, start(p.fromDate()), start(p.toDate().plusDays(1)));
        return withOwner(p, result("on-time-shipping", p, true, cols, rows, List.of(
                new SummaryItem("orders", col("orders"), t[0], ColumnType.INT),
                new SummaryItem("onTimePercent", col("onTimePercent"), pct(BigDecimal.valueOf(t[2]), BigDecimal.valueOf(t[1])), ColumnType.PERCENT),
                new SummaryItem("late", col("late"), t[1] - t[2], ColumnType.INT),
                new SummaryItem("fillRate", col("fillRate"), pct(q[1], q[0]), ColumnType.PERCENT))));
    }

    /** Finished tasks per person and task type; working time is started → completed of each task. */
    private ReportResult productivity(Params p) {
        List<Column> cols = columns("user:TEXT", "taskType:TEXT", "tasks:INT", "qty:QTY", "avgMinutes:DECIMAL",
                "hours:DECIMAL", "tasksPerHour:DECIMAL");
        String none = messages.get("report.noUser");
        List<List<Object>> rows = jdbc.query("""
                select coalesce(u.full_name, ?), t.task_type, count(*), coalesce(sum(t.done_qty), 0),
                       avg(extract(epoch from (t.completed_at - t.started_at)) / 60) filter (where t.started_at is not null),
                       coalesce(sum(extract(epoch from (t.completed_at - t.started_at))) filter (where t.started_at is not null), 0) / 3600
                from tasks t left join users u on u.id = t.assigned_to
                where t.warehouse_id = ? and t.status = 'DONE' and t.completed_at >= ? and t.completed_at < ?
                group by u.full_name, t.task_type order by 1, 2""", (rs, i) -> {
            long n = rs.getLong(3);
            BigDecimal hours = scale(rs.getBigDecimal(6), 2);
            BigDecimal perHour = hours == null || hours.signum() == 0 ? null
                    : BigDecimal.valueOf(n).divide(hours, 1, RoundingMode.HALF_UP);
            return Arrays.<Object>asList(rs.getString(1), messages.get("enum." + rs.getString(2)), n, rs.getBigDecimal(4),
                    scale(rs.getBigDecimal(5), 1), hours, perHour);
        }, none, p.warehouseId(), start(p.fromDate()), start(p.toDate().plusDays(1)));
        long tasks = rows.stream().mapToLong(r -> (Long) r.get(2)).sum();
        long people = rows.stream().map(r -> r.get(0)).distinct().count();
        return result("productivity", p, true, cols, rows, List.of(
                new SummaryItem("tasks", col("tasks"), tasks, ColumnType.INT),
                new SummaryItem("people", col("people"), people, ColumnType.INT)));
    }

    // ---------- helpers

    private ReportResult result(String code, Params p, boolean period, List<Column> cols, List<List<Object>> rows,
                                List<SummaryItem> summary) {
        Warehouse w = warehouses.findById(p.warehouseId()).orElseThrow(() -> ApiException.notFound("warehouse", p.warehouseId()));
        DateTimeFormatter d = DateTimeFormatter.ofPattern("dd/MM/yyyy");
        List<String> owner = p.ownerId() == null ? List.of()
                : jdbc.queryForList("select code || ' · ' || name from owners where id = ?", String.class, p.ownerId());
        String sub = w.getCode() + " · " + w.getName()
                + (owner.isEmpty() ? "" : " · " + messages.get("report.owner", owner.get(0)))
                + (period ? " · " + messages.get("report.period", d.format(p.fromDate()), d.format(p.toDate())) : "");
        return new ReportResult(code, messages.get("report." + code), sub, cols, rows, summary);
    }

    /**
     * Rows of the product and customer reports end with the owner's code. When the report covers every owner of a
     * warehouse that serves several, that code becomes the first column (two clients may share a SKU or a customer
     * name); otherwise it is dropped.
     */
    private ReportResult withOwner(Params p, ReportResult r) {
        boolean show = p.ownerId() == null
                && jdbc.queryForObject("select count(*) from owners where is_active", Long.class) > 1;
        List<Column> cols = new ArrayList<>(r.columns());
        if (show) {
            cols.add(0, new Column("owner", col("owner"), ColumnType.CODE));
        }
        List<List<Object>> rows = r.rows().stream().map(row -> {
            List<Object> out = new ArrayList<>(row.subList(0, row.size() - 1));
            if (show) {
                out.add(0, row.get(row.size() - 1));
            }
            return out;
        }).toList();
        return new ReportResult(r.code(), r.title(), r.subtitle(), cols, rows, r.summary());
    }

    private Map<Long, String> ownerCodes(List<StockAlert> list) {
        Map<Long, String> out = new java.util.HashMap<>();
        if (!list.isEmpty()) {
            String ids = list.stream().map(a -> String.valueOf(a.productId())).distinct().collect(java.util.stream.Collectors.joining(","));
            jdbc.query("select p.id, o.code from products p join owners o on o.id = p.owner_id where p.id in (" + ids + ")",
                    rs -> { out.put(rs.getLong(1), rs.getString(2)); });
        }
        return out;
    }

    /** Alerts of the owner's products only, when the report is for one owner. */
    private List<StockAlert> owned(Params p, List<StockAlert> list) {
        if (p.ownerId() == null || list.isEmpty()) {
            return list;
        }
        java.util.Set<Long> mine = new java.util.HashSet<>(jdbc.queryForList("select id from products where owner_id = ?", Long.class, p.ownerId()));
        return list.stream().filter(a -> mine.contains(a.productId())).toList();
    }

    private List<Column> columns(String... specs) {
        return Arrays.stream(specs).map(s -> {
            String[] kv = s.split(":");
            return new Column(kv[0], col(kv[0]), ColumnType.valueOf(kv[1]));
        }).toList();
    }

    private String col(String key) {
        return messages.get("report.col." + key);
    }

    private static List<Object> row(ResultSet rs, int n) throws SQLException {
        List<Object> r = new ArrayList<>(n);
        for (int i = 1; i <= n; i++) {
            Object v = rs.getObject(i);
            r.add(v instanceof Integer x ? Long.valueOf(x) : v instanceof Timestamp ts ? ts.toInstant() : v);
        }
        return r;
    }

    private static Timestamp start(LocalDate day) {
        return Timestamp.from(day.atStartOfDay(BUSINESS_ZONE).toInstant());
    }

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }

    private static BigDecimal pct(BigDecimal part, BigDecimal whole) {
        return whole == null || whole.signum() == 0 ? null : part.multiply(HUNDRED).divide(whole, 1, RoundingMode.HALF_UP);
    }

    private static BigDecimal qtyAccuracy(BigDecimal system, BigDecimal absDiff) {
        if (system.signum() == 0) {
            return absDiff.signum() == 0 ? HUNDRED.setScale(1) : BigDecimal.ZERO.setScale(1);
        }
        return HUNDRED.subtract(absDiff.multiply(HUNDRED).divide(system, 1, RoundingMode.HALF_UP)).max(BigDecimal.ZERO);
    }

    private static BigDecimal scale(BigDecimal v, int digits) {
        return v == null ? null : v.setScale(digits, RoundingMode.HALF_UP);
    }

    private static Object[] concat(Object[] a, Object... b) {
        Object[] out = Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }

}
