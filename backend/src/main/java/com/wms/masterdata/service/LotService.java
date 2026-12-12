package com.wms.masterdata.service;

import com.wms.common.error.ApiException;
import com.wms.common.error.ErrorCode;
import com.wms.common.web.PageResponse;
import com.wms.masterdata.domain.Lot;
import com.wms.masterdata.domain.LotStatus;
import com.wms.masterdata.repository.LotRepository;
import com.wms.system.service.AuditService;
import java.math.BigDecimal;
import java.sql.Date;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Lots (IN-03): lots are created at receipt; here they are looked up and corrected. HOLD keeps a lot out of allocation
 * without moving its stock; EXPIRED is set by expiry. Every correction is audited.
 */
@Service
public class LotService {

    public record LotView(Long id, Long productId, String sku, String productName, String lotNo, LocalDate mfgDate,
                          LocalDate expiryDate, Integer daysLeft, Long supplierId, String supplierName, String status,
                          BigDecimal qtyOnHand) {
    }

    public record LotUpdate(LocalDate mfgDate, LocalDate expiryDate, LotStatus status) {
    }

    private final JdbcTemplate jdbc;
    private final LotRepository lots;
    private final AuditService audit;

    public LotService(JdbcTemplate jdbc, LotRepository lots, AuditService audit) {
        this.jdbc = jdbc;
        this.lots = lots;
        this.audit = audit;
    }

    /** q matches lot number or SKU; expiryBefore lists lots expiring on or before the date (expired ones included). */
    @Transactional(readOnly = true)
    public PageResponse<LotView> search(Long productId, String q, LocalDate expiryBefore, String status, boolean onHandOnly,
                                        int page, int size) {
        StringBuilder where = new StringBuilder(" where 1 = 1");
        List<Object> args = new ArrayList<>();
        if (productId != null) {
            where.append(" and t.product_id = ?");
            args.add(productId);
        }
        if (q != null && !q.isBlank()) {
            where.append(" and (t.lot_no ilike ? or p.sku ilike ?)");
            String like = "%" + q.trim() + "%";
            args.add(like);
            args.add(like);
        }
        if (expiryBefore != null) {
            where.append(" and t.expiry_date <= ?");
            args.add(Date.valueOf(expiryBefore));
        }
        if (status != null && !status.isBlank()) {
            where.append(" and t.status = ?");
            args.add(status);
        }
        if (onHandOnly) {
            where.append(" and exists (select 1 from inventory_balances b where b.lot_id = t.id and b.qty_on_hand > 0)");
        }
        String from = " from lots t join products p on p.id = t.product_id left join partners s on s.id = t.supplier_id";
        long total = jdbc.queryForObject("select count(*)" + from + where, Long.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(size);
        pageArgs.add((long) page * size);
        List<LotView> rows = jdbc.query("""
                select t.id, t.product_id, p.sku, p.name, t.lot_no, t.mfg_date, t.expiry_date, t.supplier_id, s.name, t.status,
                       (select coalesce(sum(b.qty_on_hand), 0) from inventory_balances b where b.lot_id = t.id)""" + from + where
                        + " order by t.expiry_date nulls last, p.sku, t.lot_no limit ? offset ?",
                (rs, i) -> {
                    LocalDate exp = rs.getObject(7, LocalDate.class);
                    return new LotView(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4), rs.getString(5),
                            rs.getObject(6, LocalDate.class), exp,
                            exp == null ? null : (int) java.time.temporal.ChronoUnit.DAYS.between(LocalDate.now(), exp),
                            (Long) rs.getObject(8), rs.getString(9), rs.getString(10), rs.getBigDecimal(11));
                }, pageArgs.toArray());
        return new PageResponse<>(rows, page, size, total, (int) Math.ceil(total / (double) size));
    }

    @Transactional
    public LotView update(Long id, LotUpdate body) {
        Lot l = lots.findById(id).orElseThrow(() -> ApiException.notFound("lot", id));
        if (body.mfgDate() != null && body.expiryDate() != null && body.expiryDate().isBefore(body.mfgDate())) {
            throw new ApiException(ErrorCode.LOT_EXPIRY_MISMATCH, l.getLotNo());
        }
        Map<String, Object> before = snapshot(l);
        l.setMfgDate(body.mfgDate());
        l.setExpiryDate(body.expiryDate());
        if (body.status() != null) {
            l.setStatus(body.status());
        }
        lots.flush();
        Map<String, Object> after = snapshot(l);
        if (!after.equals(before)) {
            audit.log("UPDATE", "LOT", id, before, after);
        }
        return search(null, l.getLotNo(), null, null, false, 0, 50).content().stream()
                .filter(v -> v.id().equals(id)).findFirst().orElseThrow();
    }

    private static Map<String, Object> snapshot(Lot l) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("lotNo", l.getLotNo());
        m.put("mfgDate", l.getMfgDate() == null ? null : l.getMfgDate().toString());
        m.put("expiryDate", l.getExpiryDate() == null ? null : l.getExpiryDate().toString());
        m.put("status", l.getStatus() == null ? null : l.getStatus().name());
        return m;
    }
}
