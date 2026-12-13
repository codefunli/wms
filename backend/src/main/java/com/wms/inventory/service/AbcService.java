package com.wms.inventory.service;

import com.wms.auth.service.CurrentUser;
import com.wms.common.error.ApiException;
import com.wms.inventory.domain.AbcClass;
import com.wms.system.service.SettingsService;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * ABC classification by pick velocity, the basis of slotting in most WMS products: rank the products of a
 * warehouse by pick lines (or picked quantity) over the last N days; the products making up the first
 * {abc.aPercent}% of the cumulative total are A, up to {abc.bPercent}% B, the rest C. Products with stock but no
 * picks are C. A manager override always wins. Putaway then slots A near the start of the walk path, C far away.
 */
@Service
public class AbcService {

    private static final Logger log = LoggerFactory.getLogger(AbcService.class);
    private static final BigDecimal HUNDRED = new BigDecimal("100");

    public record Row(Long productId, String sku, String name, AbcClass abcClass, AbcClass overrideClass,
                      AbcClass effectiveClass, int pickLines, BigDecimal pickQty, BigDecimal cumulativePercent,
                      Instant calculatedAt) {
    }

    public record Result(Long warehouseId, int products, int a, int b, int c, int periodDays, String basis) {
    }

    private record Velocity(long productId, int lines, BigDecimal qty) {
    }

    private final JdbcTemplate jdbc;
    private final SettingsService settings;

    public AbcService(JdbcTemplate jdbc, SettingsService settings) {
        this.jdbc = jdbc;
        this.settings = settings;
    }

    /** Nightly run for every active warehouse (01:30 business time by default). */
    @Scheduled(cron = "${wms.abc.cron:0 30 1 * * *}", zone = "Asia/Ho_Chi_Minh")
    public void recalculateAll() {
        for (Long wh : jdbc.queryForList("select id from warehouses where is_active", Long.class)) {
            try {
                Result r = recalculate(wh);
                log.info("ABC recalculated for warehouse {}: {}", wh, r);
            } catch (RuntimeException e) {
                log.error("ABC recalculation failed for warehouse {}", wh, e);
            }
        }
    }

    @Transactional
    public Result recalculate(Long warehouseId) {
        int days = settings.number(SettingsService.ABC_PERIOD_DAYS, warehouseId, new BigDecimal("90")).intValue();
        BigDecimal aPct = settings.number(SettingsService.ABC_A_PERCENT, warehouseId, new BigDecimal("80"));
        BigDecimal bPct = settings.number(SettingsService.ABC_B_PERCENT, warehouseId, new BigDecimal("95"));
        boolean byQty = "QTY".equalsIgnoreCase(settings.text(SettingsService.ABC_BASIS, warehouseId, "LINES"));
        Instant since = Instant.now().minus(days, ChronoUnit.DAYS);

        // Velocity of every product that was picked, has stock, or was classified before
        Map<Long, Velocity> v = new LinkedHashMap<>();
        jdbc.query("""
                select product_id, count(*) as lines, sum(qty) as qty from inventory_transactions
                where warehouse_id = ? and txn_type = 'PICK' and performed_at >= ?
                group by product_id
                """, rs -> {
            v.put(rs.getLong(1), new Velocity(rs.getLong(1), rs.getInt(2), rs.getBigDecimal(3)));
        }, warehouseId, Timestamp.from(since));
        jdbc.queryForList("""
                select distinct product_id from inventory_balances where warehouse_id = ? and qty_on_hand > 0
                union select product_id from product_abc where warehouse_id = ?
                """, Long.class, warehouseId, warehouseId)
                .forEach(p -> v.putIfAbsent(p, new Velocity(p, 0, BigDecimal.ZERO)));

        List<Velocity> ranked = new ArrayList<>(v.values());
        Comparator<Velocity> order = byQty
                ? Comparator.comparing(Velocity::qty).reversed().thenComparing(Comparator.comparingInt(Velocity::lines).reversed())
                : Comparator.comparingInt(Velocity::lines).reversed().thenComparing(Comparator.comparing(Velocity::qty).reversed());
        ranked.sort(order.thenComparingLong(Velocity::productId));
        BigDecimal total = ranked.stream().map(x -> byQty ? x.qty() : BigDecimal.valueOf(x.lines()))
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        Timestamp now = Timestamp.from(Instant.now());
        BigDecimal cumulative = BigDecimal.ZERO;
        int a = 0, b = 0, c = 0;
        for (Velocity x : ranked) {
            BigDecimal value = byQty ? x.qty() : BigDecimal.valueOf(x.lines());
            BigDecimal before = cumulative;
            cumulative = total.signum() == 0 ? HUNDRED
                    : cumulative.add(value.multiply(HUNDRED).divide(total, 3, RoundingMode.HALF_UP)).min(HUNDRED);
            // The share before this product decides its class, so the top seller is always A
            AbcClass cls = value.signum() == 0 ? AbcClass.C
                    : before.compareTo(aPct) < 0 ? AbcClass.A
                    : before.compareTo(bPct) < 0 ? AbcClass.B : AbcClass.C;
            switch (cls) {
                case A -> a++;
                case B -> b++;
                case C -> c++;
            }
            jdbc.update("""
                    insert into product_abc (warehouse_id, product_id, abc_class, pick_lines, pick_qty, cumulative_percent, calculated_at)
                    values (?, ?, ?, ?, ?, ?, ?)
                    on conflict on constraint uq_product_abc_warehouse_product do update set
                      abc_class = excluded.abc_class, pick_lines = excluded.pick_lines, pick_qty = excluded.pick_qty,
                      cumulative_percent = excluded.cumulative_percent, calculated_at = excluded.calculated_at, updated_at = now()
                    """, warehouseId, x.productId(), cls.name(), x.lines(), x.qty(), cumulative, now);
        }
        return new Result(warehouseId, ranked.size(), a, b, c, days, byQty ? "QTY" : "LINES");
    }

    /** Effective class (override first) or null when the product was never classified in this warehouse. */
    @Transactional(readOnly = true)
    public AbcClass classOf(Long warehouseId, Long productId) {
        List<String> r = jdbc.queryForList(
                "select coalesce(override_class, abc_class) from product_abc where warehouse_id = ? and product_id = ?",
                String.class, warehouseId, productId);
        return r.isEmpty() ? null : AbcClass.valueOf(r.get(0));
    }

    @Transactional(readOnly = true)
    public List<Row> list(Long warehouseId, AbcClass effective) {
        CurrentUser.requireWarehouse(warehouseId);
        String filter = effective == null ? "" : " and coalesce(a.override_class, a.abc_class) = '" + effective.name() + "'";
        return jdbc.query("""
                select a.product_id, p.sku, p.name, a.abc_class, a.override_class, a.pick_lines, a.pick_qty,
                       a.cumulative_percent, a.calculated_at
                from product_abc a join products p on p.id = a.product_id
                where a.warehouse_id = ?""" + filter + " order by a.cumulative_percent, p.sku",
                (rs, i) -> {
                    AbcClass cls = AbcClass.valueOf(rs.getString(4));
                    String ov = rs.getString(5);
                    AbcClass over = ov == null ? null : AbcClass.valueOf(ov);
                    return new Row(rs.getLong(1), rs.getString(2), rs.getString(3), cls, over, over != null ? over : cls,
                            rs.getInt(6), rs.getBigDecimal(7), rs.getBigDecimal(8), rs.getTimestamp(9).toInstant());
                }, warehouseId);
    }

    /** Sets or clears (null) the manager override; a product not classified yet gets a C row to hold it. */
    @Transactional
    public void override(Long warehouseId, Long productId, AbcClass cls) {
        CurrentUser.requireWarehouse(warehouseId);
        Integer exists = jdbc.queryForObject("select count(*) from products where id = ?", Integer.class, productId);
        if (exists == null || exists == 0) {
            throw ApiException.notFound("product", productId);
        }
        jdbc.update("""
                insert into product_abc (warehouse_id, product_id, abc_class, override_class, calculated_at)
                values (?, ?, 'C', ?, now())
                on conflict on constraint uq_product_abc_warehouse_product do update set
                  override_class = excluded.override_class, updated_at = now(), updated_by = ?
                """, warehouseId, productId, cls == null ? null : cls.name(), CurrentUser.idOrNull());
    }
}
