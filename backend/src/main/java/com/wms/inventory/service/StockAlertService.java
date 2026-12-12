package com.wms.inventory.service;

import com.wms.auth.service.CurrentUser;
import com.wms.inventory.web.CountDtos.StockAlert;
import com.wms.system.service.SettingsService;
import java.math.BigDecimal;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Stock alerts (INV-08): low stock against products.min_stock, expiring lots and slow movers. */
@Service
@Transactional(readOnly = true)
public class StockAlertService {

    public enum AlertType { LOW_STOCK, EXPIRING, SLOW_MOVING }

    private final JdbcTemplate jdbc;
    private final SettingsService settings;

    public StockAlertService(JdbcTemplate jdbc, SettingsService settings) {
        this.jdbc = jdbc;
        this.settings = settings;
    }

    /** Look-ahead of expiry alerts of a warehouse: setting alert.expiringDays (default 60). */
    public int expiringDays(Long warehouseId) {
        return settings.number(SettingsService.ALERT_EXPIRING_DAYS, warehouseId, BigDecimal.valueOf(60)).intValue();
    }

    /** Look-back of slow-moving alerts of a warehouse: setting alert.slowMovingDays (default 90). */
    public int slowMovingDays(Long warehouseId) {
        return settings.number(SettingsService.ALERT_SLOW_MOVING_DAYS, warehouseId, BigDecimal.valueOf(90)).intValue();
    }

    /** days: look-ahead for EXPIRING, look-back for SLOW_MOVING (null: the warehouse settings); ignored for LOW_STOCK. */
    public List<StockAlert> alerts(Long warehouseId, AlertType type, Integer days) {
        // Background jobs (morning alerts) run without a user; requests always have one
        if (CurrentUser.getOrNull() != null) {
            CurrentUser.requireWarehouse(warehouseId);
        }
        return switch (type) {
            case LOW_STOCK -> jdbc.query("""
                    select p.id, p.sku, p.name, coalesce(sum(b.qty_on_hand - b.qty_reserved)
                             filter (where b.status = 'AVAILABLE'), 0) avail, p.min_stock
                    from products p
                    left join inventory_balances b on b.product_id = p.id and b.warehouse_id = ?
                    where p.is_active and p.min_stock is not null
                    group by p.id, p.sku, p.name, p.min_stock
                    having coalesce(sum(b.qty_on_hand - b.qty_reserved) filter (where b.status = 'AVAILABLE'), 0) < p.min_stock
                    order by 4, p.sku""", (rs, n) -> new StockAlert(type.name(), rs.getLong(1),
                    rs.getString(2), rs.getString(3), null, null, null, null, rs.getBigDecimal(4), rs.getBigDecimal(5), null),
                    warehouseId);
            case EXPIRING -> {
                int d = days == null ? expiringDays(warehouseId) : days;
                yield jdbc.query("""
                        select p.id, p.sku, p.name, t.id, t.lot_no, t.expiry_date, sum(b.qty_on_hand)
                        from inventory_balances b join lots t on t.id = b.lot_id join products p on p.id = b.product_id
                        where b.warehouse_id = ? and b.qty_on_hand > 0 and t.expiry_date <= ?
                        group by p.id, p.sku, p.name, t.id, t.lot_no, t.expiry_date
                        order by t.expiry_date, p.sku""", (rs, n) -> {
                    LocalDate exp = rs.getDate(6).toLocalDate();
                    return new StockAlert(type.name(), rs.getLong(1), rs.getString(2), rs.getString(3), rs.getLong(4),
                            rs.getString(5), exp, (int) java.time.temporal.ChronoUnit.DAYS.between(LocalDate.now(), exp),
                            rs.getBigDecimal(7), null, null);
                }, warehouseId, Date.valueOf(LocalDate.now().plusDays(d)));
            }
            case SLOW_MOVING -> {
                int d = days == null ? slowMovingDays(warehouseId) : days;
                yield jdbc.query("""
                        select p.id, p.sku, p.name, sum(b.qty_on_hand),
                               (select max(x.performed_at) from inventory_transactions x
                                where x.product_id = p.id and x.warehouse_id = ? and x.txn_type = 'PICK') last_pick
                        from inventory_balances b join products p on p.id = b.product_id
                        where b.warehouse_id = ? and b.qty_on_hand > 0
                        group by p.id, p.sku, p.name
                        having not exists (select 1 from inventory_transactions x where x.product_id = p.id
                                           and x.warehouse_id = ? and x.txn_type = 'PICK' and x.performed_at >= now() - make_interval(days => ?))
                        order by last_pick nulls first, p.sku""", (rs, n) -> {
                    Timestamp last = rs.getTimestamp(5);
                    return new StockAlert(type.name(), rs.getLong(1), rs.getString(2), rs.getString(3), null, null, null, null,
                            rs.getBigDecimal(4), null, last == null ? null : last.toInstant());
                }, warehouseId, warehouseId, warehouseId, d);
            }
        };
    }
}
