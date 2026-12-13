package com.wms.inventory.service;

import com.wms.auth.service.AuthenticatedUser;
import com.wms.auth.service.CurrentUser;
import com.wms.common.error.ApiException;
import com.wms.inventory.domain.StockStatus;
import com.wms.inventory.domain.TxnType;
import com.wms.inventory.web.InventoryDtos.BalanceView;
import com.wms.inventory.web.InventoryDtos.ProductSummary;
import com.wms.inventory.web.InventoryDtos.TxnView;
import com.wms.masterdata.domain.Location;
import com.wms.masterdata.repository.LocationRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Read-only stock queries. Results are always limited to the warehouses the user may see:
 * an explicit warehouseId is checked, otherwise non-admin users get their assigned warehouses only.
 */
@Service
@Transactional(readOnly = true)
public class InventoryQueryService {

    private static final ZoneId ZONE = ZoneId.of("Asia/Ho_Chi_Minh");

    private final EntityManager em;
    private final LocationRepository locations;

    public InventoryQueryService(EntityManager em, LocationRepository locations) {
        this.em = em;
        this.locations = locations;
    }

    public record BalanceFilter(Long warehouseId, Long productId, Long locationId, Long lotId, StockStatus status,
                                LocalDate expiryBefore, boolean availableOnly) {
    }

    public record TxnFilter(Long warehouseId, Long productId, Long locationId, TxnType txnType, String refType,
                            Long refId, LocalDate fromDate, LocalDate toDate, Long performedBy) {
    }

    private static final String BALANCE_FROM = """
             from InventoryBalance b
             join Location l on l.id = b.locationId
             join Product p on p.id = b.productId
             left join Lot lt on lt.id = b.lotId
             where b.qtyOnHand > 0
            """;

    public Page<BalanceView> balances(BalanceFilter f, Pageable pageable) {
        Where w = new Where(BALANCE_FROM);
        scope(w, "b.warehouseId", f.warehouseId());
        w.and("b.productId = :productId", "productId", f.productId());
        w.and("b.locationId = :locationId", "locationId", f.locationId());
        w.and("b.lotId = :lotId", "lotId", f.lotId());
        w.and("b.status = :status", "status", f.status());
        w.and("lt.expiryDate < :expiryBefore", "expiryBefore", f.expiryBefore());
        if (f.availableOnly()) {
            w.and("b.status = :avail and b.qtyOnHand > b.qtyReserved", "avail", StockStatus.AVAILABLE);
        }
        String select = """
                select new com.wms.inventory.web.InventoryDtos$BalanceView(
                  b.id, b.warehouseId, b.locationId, l.code, b.productId, p.sku, p.name, b.lotId, lt.lotNo,
                  lt.expiryDate, b.status, b.qtyOnHand, b.qtyReserved, b.qtyOnHand - b.qtyReserved)
                """;
        return page(select + w.jpql + " order by p.sku, lt.expiryDate nulls last, l.code, b.status",
                "select count(b)" + w.jpql, w.params, BalanceView.class, pageable);
    }

    public Page<ProductSummary> summary(Long warehouseId, String q, Pageable pageable) {
        Where w = new Where(BALANCE_FROM);
        scope(w, "b.warehouseId", warehouseId);
        if (q != null && !q.isBlank()) {
            w.and("(lower(p.sku) like :q or lower(p.name) like :q)", "q", "%" + q.trim().toLowerCase() + "%");
        }
        String select = """
                select new com.wms.inventory.web.InventoryDtos$ProductSummary(
                  p.id, p.sku, p.name, sum(b.qtyOnHand), sum(b.qtyReserved),
                  sum(case when b.status = com.wms.inventory.domain.StockStatus.AVAILABLE
                           then b.qtyOnHand - b.qtyReserved else 0 end),
                  count(distinct b.locationId))
                """;
        return page(select + w.jpql + " group by p.id, p.sku, p.name order by p.sku",
                "select count(distinct p.id)" + w.jpql, w.params, ProductSummary.class, pageable);
    }

    /** What is at one location right now (PDA scans a bin). */
    public List<BalanceView> byLocation(Long locationId) {
        Location location = locations.findById(locationId)
                .orElseThrow(() -> ApiException.notFound("location", locationId));
        return balances(new BalanceFilter(location.getWarehouseId(), null, locationId, null, null, null, false),
                Pageable.ofSize(500)).getContent();
    }

    public Page<TxnView> transactions(TxnFilter f, Pageable pageable) {
        Where w = new Where("""
                 from InventoryTransaction t
                 join Product p on p.id = t.productId
                 left join Lot lt on lt.id = t.lotId
                 left join Location fl on fl.id = t.fromLocationId
                 left join Location tl on tl.id = t.toLocationId
                 where 1 = 1
                """);
        scope(w, "t.warehouseId", f.warehouseId());
        w.and("t.productId = :productId", "productId", f.productId());
        w.and("(t.fromLocationId = :locationId or t.toLocationId = :locationId)", "locationId", f.locationId());
        w.and("t.txnType = :txnType", "txnType", f.txnType());
        w.and("t.refType = :refType", "refType", f.refType());
        w.and("t.refId = :refId", "refId", f.refId());
        w.and("t.performedBy = :performedBy", "performedBy", f.performedBy());
        // Dates are business days in the warehouse time zone; toDate is inclusive
        w.and("t.performedAt >= :fromTs", "fromTs", f.fromDate() == null ? null : f.fromDate().atStartOfDay(ZONE).toInstant());
        w.and("t.performedAt < :toTs", "toTs", f.toDate() == null ? null : f.toDate().plusDays(1).atStartOfDay(ZONE).toInstant());
        String select = """
                select new com.wms.inventory.web.InventoryDtos$TxnView(
                  t.id, t.txnNo, t.txnType, t.warehouseId, t.productId, p.sku, t.lotId, lt.lotNo,
                  t.fromLocationId, fl.code, t.toLocationId, tl.code, t.fromStatus, t.toStatus, t.qty,
                  t.refType, t.refId, t.refLineId, t.reasonCode, t.performedBy, t.performedAt)
                """;
        return page(select + w.jpql + " order by t.performedAt desc, t.id desc",
                "select count(t)" + w.jpql, w.params, TxnView.class, pageable);
    }

    /** Restricts a query to the warehouse asked for (after an access check) or to the user's warehouses. */
    private static void scope(Where w, String column, Long warehouseId) {
        if (warehouseId != null) {
            CurrentUser.requireWarehouse(warehouseId);
            w.and(column + " = :warehouseId", "warehouseId", warehouseId);
            return;
        }
        AuthenticatedUser user = CurrentUser.require();
        if (!user.allWarehouses()) {
            // An empty list would be invalid JPQL; -1 matches nothing
            w.and(column + " in :whs", "whs", user.warehouseIds().isEmpty() ? List.of(-1L) : List.copyOf(user.warehouseIds()));
        }
    }

    private <T> Page<T> page(String jpql, String countJpql, Map<String, Object> params, Class<T> type, Pageable pageable) {
        TypedQuery<T> query = em.createQuery(jpql, type);
        TypedQuery<Long> count = em.createQuery(countJpql, Long.class);
        params.forEach((k, v) -> {
            query.setParameter(k, v);
            count.setParameter(k, v);
        });
        query.setFirstResult((int) pageable.getOffset());
        query.setMaxResults(pageable.getPageSize());
        return new PageImpl<>(query.getResultList(), pageable, count.getSingleResult());
    }

    /** Accumulates optional "and" conditions; a condition is skipped when its parameter value is null. */
    private static final class Where {
        private String jpql;
        private final Map<String, Object> params = new HashMap<>();

        Where(String base) {
            this.jpql = base;
        }

        void and(String condition, String param, Object value) {
            if (value == null) {
                return;
            }
            jpql += " and " + condition;
            params.put(param, value);
        }
    }
}
