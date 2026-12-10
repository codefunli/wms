package com.wms.inventory.repository;

import com.wms.inventory.domain.InventoryBalance;
import com.wms.inventory.service.StockKey;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Row creation and pessimistic locking for inventory_balances; used only by InventoryService. */
@Repository
public class InventoryBalanceLocks {

    private final JdbcTemplate jdbc;
    private final EntityManager em;

    public InventoryBalanceLocks(JdbcTemplate jdbc, EntityManager em) {
        this.jdbc = jdbc;
        this.em = em;
    }

    /**
     * Returns the id of the row for this key, creating an empty row if none exists.
     * ON CONFLICT makes concurrent creation of the same key safe; the unique constraint is NULLS NOT DISTINCT,
     * so a NULL lot is one key, not many.
     */
    public long ensureRow(StockKey key) {
        jdbc.update("""
                insert into inventory_balances (warehouse_id, location_id, product_id, lot_id, status)
                values (?, ?, ?, ?, ?)
                on conflict on constraint uq_inventory_balances_location_product_lot_status do nothing
                """, key.warehouseId(), key.locationId(), key.productId(), key.lotId(), key.status().name());
        return jdbc.queryForObject("""
                select id from inventory_balances
                where location_id = ? and product_id = ? and lot_id is not distinct from ? and status = ?
                """, Long.class, key.locationId(), key.productId(), key.lotId(), key.status().name());
    }

    /** Existing row id for the key, or null. Never creates a row (issuing from a missing row is an error). */
    public Long findRowId(StockKey key) {
        return jdbc.query("""
                select id from inventory_balances
                where location_id = ? and product_id = ? and lot_id is not distinct from ? and status = ?
                """, rs -> rs.next() ? rs.getLong(1) : null,
                key.locationId(), key.productId(), key.lotId(), key.status().name());
    }

    /**
     * SELECT ... FOR UPDATE on the given rows in ascending id order (design doc 8.1), so two operations that
     * touch the same rows in opposite directions cannot deadlock. If a row was already loaded unlocked in this
     * transaction and has changed since, Hibernate fails the version check and TxRetry runs the work again.
     */
    public Map<Long, InventoryBalance> lockInOrder(long... ids) {
        Map<Long, InventoryBalance> rows = new LinkedHashMap<>();
        Arrays.stream(ids).distinct().sorted().forEach(id ->
                rows.put(id, em.find(InventoryBalance.class, id, LockModeType.PESSIMISTIC_WRITE)));
        return rows;
    }
}
