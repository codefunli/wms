package com.wms.inventory.service;

import com.wms.auth.service.CurrentUser;
import com.wms.common.error.ApiException;
import com.wms.common.error.ErrorCode;
import com.wms.common.i18n.Messages;
import com.wms.common.sequence.DocumentNumberService;
import com.wms.inventory.domain.InventoryBalance;
import com.wms.inventory.domain.InventoryTransaction;
import com.wms.inventory.domain.StockStatus;
import com.wms.inventory.domain.TxnType;
import com.wms.inventory.repository.InventoryBalanceLocks;
import com.wms.inventory.repository.InventoryTransactionRepository;
import com.wms.masterdata.domain.Location;
import com.wms.masterdata.domain.LocationStatus;
import com.wms.masterdata.domain.Lot;
import com.wms.masterdata.domain.Product;
import com.wms.masterdata.repository.LocationRepository;
import com.wms.masterdata.repository.LotRepository;
import com.wms.masterdata.repository.ProductRepository;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The only code allowed to change inventory_balances (design doc 8.1).
 *
 * <ul>
 *   <li>Every method joins the caller's transaction, so the stock change, its ledger row and the caller's
 *       document update commit or roll back together.</li>
 *   <li>Rows are locked with SELECT ... FOR UPDATE in ascending id order.</li>
 *   <li>Invariants: on_hand >= 0, reserved >= 0, reserved <= on_hand; violations raise INSUFFICIENT_STOCK.</li>
 *   <li>Every change of on_hand or status writes exactly one inventory_transactions row;
 *       reserve / release do not.</li>
 * </ul>
 */
@Service
@Transactional(propagation = Propagation.MANDATORY)
public class InventoryService {

    private static final int MAX_SCALE = 3;

    private final InventoryBalanceLocks locks;
    private final InventoryTransactionRepository ledger;
    private final ProductRepository products;
    private final LocationRepository locations;
    private final LotRepository lots;
    private final DocumentNumberService numbers;
    private final Messages messages;
    private final StockChangeTracker changes;
    private final LpnTracker lpns;

    public InventoryService(InventoryBalanceLocks locks, InventoryTransactionRepository ledger,
                            ProductRepository products, LocationRepository locations, LotRepository lots,
                            DocumentNumberService numbers, Messages messages,
                            StockChangeTracker changes, LpnTracker lpns) {
        this.changes = changes;
        this.lpns = lpns;
        this.locks = locks;
        this.ledger = ledger;
        this.products = products;
        this.locations = locations;
        this.lots = lots;
        this.numbers = numbers;
        this.messages = messages;
    }

    /** Adds stock at a location (receiving, returns, positive adjustments). */
    public InventoryTransaction receive(StockKey key, BigDecimal qty, TxnType type, DocRef ref) {
        checkQty(qty);
        validate(key, true);
        InventoryBalance row = locks.lockInOrder(locks.ensureRow(key)).values().iterator().next();
        row.setQtyOnHand(row.getQtyOnHand().add(qty));
        changes.touched(key.warehouseId(), key.productId());
        return record(type, key, null, key, qty, ref);
    }

    /** Removes stock from a location (shipping, negative adjustments, scrap). */
    public InventoryTransaction issue(StockKey key, BigDecimal qty, boolean consumeReservation, TxnType type, DocRef ref) {
        checkQty(qty);
        Product product = validate(key, false);
        InventoryBalance row = lockExisting(key, product, qty);
        take(row, product, qty, consumeReservation);
        changes.touched(key.warehouseId(), key.productId());
        lpns.decreased(key);
        return record(type, key, key, null, qty, ref);
    }

    /**
     * Moves stock between locations and/or statuses in one step.
     * With carryReservation the reserved quantity moves too (picking reserved stock to the packing area).
     */
    public InventoryTransaction move(StockKey from, StockKey to, BigDecimal qty, boolean carryReservation,
                                     TxnType type, DocRef ref) {
        checkQty(qty);
        if (from.equals(to)) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.sameStockKey"));
        }
        Product product = validate(from, false);
        validate(to, true);
        Long fromId = locks.findRowId(from);
        if (fromId == null) {
            throw insufficient(product, qty, BigDecimal.ZERO);
        }
        long toId = locks.ensureRow(to);
        Map<Long, InventoryBalance> rows = locks.lockInOrder(fromId, toId);
        InventoryBalance src = rows.get(fromId);
        InventoryBalance dst = rows.get(toId);
        take(src, product, qty, carryReservation);
        dst.setQtyOnHand(dst.getQtyOnHand().add(qty));
        if (carryReservation) {
            dst.setQtyReserved(dst.getQtyReserved().add(qty));
        }
        changes.touched(from.warehouseId(), from.productId());
        if (!from.locationId().equals(to.locationId())) {
            lpns.decreased(from);
        }
        return record(type, from, from, to, qty, ref);
    }

    /** For callers that change balances with SQL of their own (bulk reservations): keeps stock webhooks complete. */
    public void noteChanged(Long warehouseId, Long productId) {
        changes.touched(warehouseId, productId);
    }

    /** Reserves available stock on one balance row for an outbound order; no ledger entry. */
    public void reserve(long balanceId, BigDecimal qty) {
        checkQty(qty);
        InventoryBalance row = locks.lockInOrder(balanceId).get(balanceId);
        if (row == null) {
            throw ApiException.notFound("balance", balanceId);
        }
        CurrentUser.requireWarehouse(row.getWarehouseId());
        BigDecimal available = row.getStatus() == StockStatus.AVAILABLE ? available(row) : BigDecimal.ZERO;
        if (available.compareTo(qty) < 0) {
            throw insufficient(products.findById(row.getProductId()).orElseThrow(), qty, available);
        }
        row.setQtyReserved(row.getQtyReserved().add(qty));
        changes.touched(row.getWarehouseId(), row.getProductId());
    }

    /** Releases previously reserved stock; no ledger entry. */
    public void release(long balanceId, BigDecimal qty) {
        checkQty(qty);
        InventoryBalance row = locks.lockInOrder(balanceId).get(balanceId);
        if (row == null) {
            throw ApiException.notFound("balance", balanceId);
        }
        CurrentUser.requireWarehouse(row.getWarehouseId());
        if (row.getQtyReserved().compareTo(qty) < 0) {
            throw new ApiException(ErrorCode.INVALID_STATE,
                    messages.get("state.releaseExceedsReserved", row.getQtyReserved(), qty));
        }
        row.setQtyReserved(row.getQtyReserved().subtract(qty));
        changes.touched(row.getWarehouseId(), row.getProductId());
    }

    // ---------- internals

    private InventoryBalance lockExisting(StockKey key, Product product, BigDecimal qty) {
        Long id = locks.findRowId(key);
        if (id == null) {
            throw insufficient(product, qty, BigDecimal.ZERO);
        }
        return locks.lockInOrder(id).get(id);
    }

    /** Takes qty out of a locked row, either from its free stock or from its reserved part. */
    private void take(InventoryBalance row, Product product, BigDecimal qty, boolean fromReserved) {
        if (fromReserved) {
            if (row.getQtyReserved().compareTo(qty) < 0) {
                throw insufficient(product, qty, row.getQtyReserved());
            }
            row.setQtyReserved(row.getQtyReserved().subtract(qty));
        } else if (available(row).compareTo(qty) < 0) {
            throw insufficient(product, qty, available(row));
        }
        row.setQtyOnHand(row.getQtyOnHand().subtract(qty));
    }

    private static BigDecimal available(InventoryBalance row) {
        return row.getQtyOnHand().subtract(row.getQtyReserved());
    }

    /**
     * Checks the key against master data and the user's warehouse scope.
     * Incoming stock may not go to a blocked location; lot-tracked products need a lot of that product.
     */
    private Product validate(StockKey key, boolean incoming) {
        CurrentUser.requireWarehouse(key.warehouseId());
        Product product = products.findById(key.productId())
                .orElseThrow(() -> ApiException.notFound("product", key.productId()));
        Location location = locations.findById(key.locationId())
                .orElseThrow(() -> ApiException.notFound("location", key.locationId()));
        if (!location.getWarehouseId().equals(key.warehouseId())) {
            throw new ApiException(ErrorCode.INVALID_STATE,
                    messages.get("state.locationOtherWarehouse", location.getCode(), key.warehouseId()));
        }
        if (incoming && location.getStatus() == LocationStatus.BLOCKED) {
            throw new ApiException(ErrorCode.LOCATION_BLOCKED, location.getCode());
        }
        if (key.lotId() == null) {
            if (Boolean.TRUE.equals(product.getTrackLot())) {
                throw new ApiException(ErrorCode.LOT_REQUIRED, product.getSku());
            }
        } else {
            Lot lot = lots.findById(key.lotId()).orElseThrow(() -> ApiException.notFound("lot", key.lotId()));
            if (!lot.getProductId().equals(product.getId())) {
                throw new ApiException(ErrorCode.INVALID_STATE,
                        messages.get("state.lotOtherProduct", lot.getLotNo(), product.getSku()));
            }
        }
        return product;
    }

    /** Quantities are in the base unit, strictly positive, with at most 3 decimals (design doc 8.2: never rounded). */
    private static void checkQty(BigDecimal qty) {
        if (qty == null || qty.signum() <= 0 || qty.stripTrailingZeros().scale() > MAX_SCALE) {
            throw new ApiException(ErrorCode.INVALID_QUANTITY, qty);
        }
    }

    private static ApiException insufficient(Product product, BigDecimal needed, BigDecimal available) {
        return new ApiException(ErrorCode.INSUFFICIENT_STOCK, product.getSku(), needed, available);
    }

    private InventoryTransaction record(TxnType type, StockKey key, StockKey from, StockKey to, BigDecimal qty, DocRef ref) {
        InventoryTransaction t = new InventoryTransaction();
        t.setTxnNo(numbers.next("GD"));
        t.setTxnType(type);
        t.setWarehouseId(key.warehouseId());
        t.setProductId(key.productId());
        t.setLotId(key.lotId());
        t.setFromLocationId(from == null ? null : from.locationId());
        t.setFromStatus(from == null ? null : from.status());
        t.setToLocationId(to == null ? null : to.locationId());
        t.setToStatus(to == null ? null : to.status());
        t.setQty(qty);
        DocRef r = ref == null ? DocRef.NONE : ref;
        t.setRefType(r.refType());
        t.setRefId(r.refId());
        t.setRefLineId(r.refLineId());
        t.setReasonCode(r.reasonCode());
        t.setPerformedBy(CurrentUser.require().id());
        t.setPerformedAt(Instant.now());
        return ledger.save(t);
    }
}
