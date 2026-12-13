package com.wms.inventory.service;

import com.wms.auth.service.CurrentUser;
import com.wms.common.error.ApiException;
import com.wms.common.error.ErrorCode;
import com.wms.inventory.domain.CycleCount;
import com.wms.inventory.domain.CycleCountLine;
import com.wms.inventory.domain.CycleCountStatus;
import com.wms.inventory.domain.SerialStatus;
import com.wms.inventory.web.CountDtos.CountSerialView;
import com.wms.inventory.web.CountDtos.SerialFinding;
import com.wms.masterdata.domain.Product;
import com.wms.masterdata.repository.ProductRepository;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Serials in stock counts (design doc 8.10, 8.25). For a serial-tracked product the counted quantity of a line is
 * the number of serials scanned there. On completion, serials seen on the shelf are put in stock in the counted
 * warehouse, and serials in stock on the books that nobody found become MISSING, but only for a product whose every
 * bin with stock in the warehouse was part of the count (otherwise the unit may simply be in a bin not counted).
 */
@Service
@Transactional
public class CountSerialService {

    /** Bins of a count: one COUNT task per bin, recounts add tasks for the same bins. */
    private static final String COUNT_BINS = "select t.from_location_id from tasks t where t.ref_type = '" + CycleCountService.REF_TYPE
            + "' and t.ref_id = ? and t.task_type = 'COUNT'";

    private final JdbcTemplate jdbc;
    private final SerialService serials;
    private final ProductRepository products;

    public CountSerialService(JdbcTemplate jdbc, SerialService serials, ProductRepository products) {
        this.jdbc = jdbc;
        this.serials = serials;
        this.products = products;
    }

    /** Records the serials of a line; replace = the line's earlier serials are dropped first (a SET count). */
    public void record(CycleCount c, CycleCountLine line, Product p, List<String> scanned, boolean replace, Long lpnId) {
        if (replace) {
            clearLine(line.getId());
        }
        for (String s : scanned) {
            List<String> where = jdbc.queryForList("""
                    select l.code from cycle_count_serials k join cycle_count_lines x on x.id = k.line_id
                    join locations l on l.id = x.location_id where k.cycle_count_id = ? and k.product_id = ? and k.serial_no = ?""",
                    String.class, c.getId(), p.getId(), s);
            if (!where.isEmpty()) {
                throw new ApiException(ErrorCode.SERIAL_ALREADY_COUNTED, s, where.get(0));
            }
            SerialService.Serial x = serials.forCount(p, s);
            jdbc.update("""
                    insert into cycle_count_serials (cycle_count_id, line_id, product_id, serial_no, serial_id, found_status,
                      found_warehouse_id, lpn_id, created_by) values (?, ?, ?, ?, ?, ?, ?, ?, ?)""",
                    c.getId(), line.getId(), p.getId(), s, x == null ? null : x.id(), x == null ? null : x.status().name(),
                    x == null ? null : x.warehouseId(), lpnId, CurrentUser.idOrNull());
        }
    }

    public void clearLine(Long lineId) {
        jdbc.update("delete from cycle_count_serials where line_id = ?", lineId);
    }

    /** Drops the serials counted on a pallet (it is being counted again). */
    public void clearLpn(Long countId, Long lpnId) {
        jdbc.update("delete from cycle_count_serials where cycle_count_id = ? and lpn_id = ?", countId, lpnId);
    }

    /** Serials the count changes; MISSING is left out when the caller may not see the books (blind count). */
    @Transactional(readOnly = true)
    public List<CountSerialView> findings(CycleCount c, boolean showMissing) {
        List<CountSerialView> out = new ArrayList<>(jdbc.query("""
                select k.serial_no, k.product_id, p.sku, l.code, k.found_status, w.code
                from cycle_count_serials k join products p on p.id = k.product_id
                join cycle_count_lines x on x.id = k.line_id join locations l on l.id = x.location_id
                left join warehouses w on w.id = k.found_warehouse_id
                where k.cycle_count_id = ? and (k.serial_id is null or k.found_status <> 'IN_STOCK' or k.found_warehouse_id <> ?)
                order by p.sku, k.serial_no""",
                (rs, i) -> new CountSerialView(rs.getString(1), rs.getLong(2), rs.getString(3), SerialFinding.FOUND, rs.getString(4),
                        rs.getString(5) == null ? null : SerialStatus.valueOf(rs.getString(5)), rs.getString(6)),
                c.getId(), c.getWarehouseId()));
        if (!showMissing) {
            return out;
        }
        if (c.getStatus() == CycleCountStatus.COMPLETED) {
            out.addAll(jdbc.query("""
                    select s.serial_no, s.product_id, p.sku, w.code from serial_events e join serial_numbers s on s.id = e.serial_id
                    join products p on p.id = s.product_id join warehouses w on w.id = e.warehouse_id
                    where e.ref_type = ? and e.ref_id = ? and e.event = 'COUNT_MISSING' order by p.sku, s.serial_no""",
                    (rs, i) -> new CountSerialView(rs.getString(1), rs.getLong(2), rs.getString(3), SerialFinding.MISSING, null,
                            SerialStatus.IN_STOCK, rs.getString(4)), CycleCountService.REF_TYPE, c.getId()));
        } else if (c.getStatus() != CycleCountStatus.CANCELLED) {
            for (Map<String, Object> m : missing(c)) {
                out.add(new CountSerialView((String) m.get("serial_no"), (Long) m.get("product_id"), (String) m.get("sku"),
                        SerialFinding.MISSING, null, SerialStatus.IN_STOCK, (String) m.get("wh")));
            }
        }
        return out;
    }

    /** Count completion: found serials go in stock here, unfound ones become MISSING. */
    public void complete(CycleCount c) {
        for (Map<String, Object> m : jdbc.queryForList("""
                select k.product_id, k.serial_no, x.lot_id from cycle_count_serials k join cycle_count_lines x on x.id = k.line_id
                where k.cycle_count_id = ? and (k.serial_id is null or k.found_status <> 'IN_STOCK' or k.found_warehouse_id <> ?)
                order by k.id""", c.getId(), c.getWarehouseId())) {
            Product p = products.findById((Long) m.get("product_id")).orElseThrow();
            serials.foundByCount(p, (String) m.get("serial_no"), c.getWarehouseId(), (Long) m.get("lot_id"), c.getId(), c.getCountNo());
        }
        for (Map<String, Object> m : missing(c)) {
            serials.missingByCount((Long) m.get("id"), c.getId(), c.getCountNo());
        }
    }

    /**
     * Serials in stock in the warehouse, of serial-tracked products counted here, not scanned, for products with no
     * stock in a bin outside the count.
     */
    private List<Map<String, Object>> missing(CycleCount c) {
        return jdbc.queryForList("""
                select s.id, s.serial_no, s.product_id, p.sku, w.code wh
                from serial_numbers s join products p on p.id = s.product_id join warehouses w on w.id = s.warehouse_id
                where s.warehouse_id = ? and s.status = 'IN_STOCK' and p.track_serial
                  and s.product_id in (select x.product_id from cycle_count_lines x where x.cycle_count_id = ?)
                  and not exists (select 1 from cycle_count_lines x where x.cycle_count_id = ? and x.product_id = s.product_id
                                  and x.status <> 'COUNTED')
                  and not exists (select 1 from cycle_count_serials k where k.cycle_count_id = ? and k.product_id = s.product_id
                                  and k.serial_no = s.serial_no)
                  and not exists (select 1 from inventory_balances b where b.warehouse_id = s.warehouse_id and b.product_id = s.product_id
                                  and b.qty_on_hand > 0 and b.location_id not in (""" + COUNT_BINS + """
                ))
                order by p.sku, s.serial_no""", c.getWarehouseId(), c.getId(), c.getId(), c.getId(), c.getId());
    }
}
