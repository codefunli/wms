package com.wms.inventory.service;

import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Keeps LPN contents consistent with stock (design doc 8.26). LPNs are a tracking layer above the balances per
 * location, so any flow that takes stock out of a location (picking, adjustments, counts, moves of loose goods)
 * works unchanged. InventoryService reports every (location, product, lot) it takes from; before commit, where the
 * LPNs at that location hold more than the location has on hand, the difference is taken out of the LPNs, smallest
 * content first (the pallet already opened). LPNs left with nothing become EMPTY.
 */
@Component
public class LpnTracker {

    private static final Object KEY = new Object();

    private record Spot(Long locationId, Long productId, Long lotId) {
    }

    private final JdbcTemplate jdbc;
    private final EntityManager em;

    public LpnTracker(JdbcTemplate jdbc, EntityManager em) {
        this.jdbc = jdbc;
        this.em = em;
    }

    @SuppressWarnings("unchecked")
    public void decreased(StockKey key) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            return;
        }
        Set<Spot> pending = (Set<Spot>) TransactionSynchronizationManager.getResource(KEY);
        if (pending == null) {
            Set<Spot> created = new LinkedHashSet<>();
            TransactionSynchronizationManager.bindResource(KEY, created);
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void beforeCommit(boolean readOnly) {
                    em.flush();
                    created.forEach(LpnTracker.this::reconcile);
                }

                @Override
                public void afterCompletion(int status) {
                    TransactionSynchronizationManager.unbindResourceIfPossible(KEY);
                }
            });
            pending = created;
        }
        pending.add(new Spot(key.locationId(), key.productId(), key.lotId()));
    }

    private void reconcile(Spot s) {
        List<Map<String, Object>> contents = jdbc.queryForList("""
                select c.id, c.lpn_id, c.qty from lpn_contents c join lpns l on l.id = c.lpn_id
                where l.location_id = ? and l.status = 'ACTIVE' and c.product_id = ? and c.lot_id is not distinct from ?
                order by c.qty, l.id desc for update of c""", s.locationId(), s.productId(), s.lotId());
        if (contents.isEmpty()) {
            return;
        }
        BigDecimal onHand = jdbc.queryForObject("""
                select coalesce(sum(qty_on_hand), 0) from inventory_balances
                where location_id = ? and product_id = ? and lot_id is not distinct from ?""", BigDecimal.class,
                s.locationId(), s.productId(), s.lotId());
        BigDecimal inLpns = contents.stream().map(c -> (BigDecimal) c.get("qty")).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal excess = inLpns.subtract(onHand);
        for (Map<String, Object> c : contents) {
            if (excess.signum() <= 0) {
                break;
            }
            BigDecimal qty = (BigDecimal) c.get("qty");
            BigDecimal take = excess.min(qty);
            if (take.compareTo(qty) == 0) {
                jdbc.update("delete from lpn_contents where id = ?", c.get("id"));
            } else {
                jdbc.update("update lpn_contents set qty = qty - ?, updated_at = now() where id = ?", take, c.get("id"));
            }
            emptyIfNothingLeft((Long) c.get("lpn_id"));
            excess = excess.subtract(take);
        }
    }

    /** An LPN without contents is EMPTY and no longer at a location (its label can be used again). */
    public void emptyIfNothingLeft(Long lpnId) {
        jdbc.update("""
                update lpns set status = 'EMPTY', location_id = null, version = version + 1, updated_at = now()
                where id = ? and status = 'ACTIVE' and not exists (select 1 from lpn_contents where lpn_id = ?)""", lpnId, lpnId);
    }
}
