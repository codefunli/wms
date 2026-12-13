package com.wms;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.wms.common.error.ApiException;
import com.wms.common.error.ErrorCode;
import com.wms.common.tx.TxRetry;
import com.wms.inventory.domain.InventoryTransaction;
import com.wms.inventory.domain.StockStatus;
import com.wms.inventory.domain.TxnType;
import com.wms.inventory.service.DocRef;
import com.wms.inventory.service.InventoryService;
import com.wms.inventory.service.StockKey;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;

@IntegrationTest
class InventoryServiceTest {

    @Autowired
    InventoryService inventory;
    @Autowired
    TxRetry tx;
    @Autowired
    JdbcTemplate jdbc;

    TestData data;
    long wh;
    long zone;
    long a;
    long b;
    long product;

    @BeforeEach
    void setUp() {
        data = new TestData(jdbc);
        wh = data.warehouse();
        zone = data.zone(wh);
        a = data.location(wh, zone, "A-" + data.tag);
        b = data.location(wh, zone, "B-" + data.tag);
        product = data.product(false);
        TestData.signIn(data.adminId(), true);
    }

    @AfterEach
    void signOut() {
        SecurityContextHolder.clearContext();
    }

    StockKey at(long location) {
        return new StockKey(wh, location, product, null, StockStatus.AVAILABLE);
    }

    static BigDecimal q(String v) {
        return new BigDecimal(v);
    }

    Map<String, Object> row(long location, StockStatus status) {
        return jdbc.queryForMap("""
                select qty_on_hand, qty_reserved, qty_available from inventory_balances
                where location_id = ? and product_id = ? and status = ?""", location, product, status.name());
    }

    BigDecimal onHand(long location) {
        return (BigDecimal) row(location, StockStatus.AVAILABLE).get("qty_on_hand");
    }

    long ledgerRows() {
        return jdbc.queryForObject("select count(*) from inventory_transactions where product_id = ?", Long.class, product);
    }

    ErrorCode codeOf(Runnable r) {
        try {
            r.run();
        } catch (ApiException e) {
            return e.code();
        }
        throw new AssertionError("expected ApiException");
    }

    @Test
    void receiveMoveIssueKeepLedgerInStep() {
        InventoryTransaction t = tx.run(() -> inventory.receive(at(a), q("100"), TxnType.RECEIPT, new DocRef("RECEIPT", 7L, 9L, null)));
        assertThat(t.getTxnNo()).matches("GD-\\d{8}-\\d{4}");
        tx.run(() -> inventory.move(at(a), at(b), q("30.5"), false, TxnType.MOVE, DocRef.NONE));
        tx.run(() -> inventory.issue(at(b), q("0.5"), false, TxnType.SHIP, DocRef.NONE));

        assertThat(onHand(a)).isEqualByComparingTo("69.5");
        assertThat(onHand(b)).isEqualByComparingTo("30");
        assertThat(ledgerRows()).isEqualTo(3);
        // The ledger reproduces the balances: received minus issued equals what is on hand
        BigDecimal net = jdbc.queryForObject("""
                select sum(case when txn_type = 'RECEIPT' then qty when txn_type = 'SHIP' then -qty else 0 end)
                from inventory_transactions where product_id = ?""", BigDecimal.class, product);
        assertThat(net).isEqualByComparingTo(onHand(a).add(onHand(b)));
        assertThat(jdbc.queryForObject("select ref_line_id from inventory_transactions where txn_no = ?", Long.class, t.getTxnNo()))
                .isEqualTo(9L);
    }

    @Test
    void reservationsProtectStock() {
        tx.run(() -> inventory.receive(at(a), q("100"), TxnType.RECEIPT, DocRef.NONE));
        long rowId = jdbc.queryForObject("select id from inventory_balances where location_id = ? and product_id = ?", Long.class, a, product);
        tx.run(() -> {
            inventory.reserve(rowId, q("80"));
            return null;
        });
        assertThat(row(a, StockStatus.AVAILABLE).get("qty_available")).isEqualTo(q("20.000"));

        // Free stock is 20, so moving 30 of it fails and changes nothing
        assertThat(codeOf(() -> tx.run(() -> inventory.move(at(a), at(b), q("30"), false, TxnType.MOVE, DocRef.NONE))))
                .isEqualTo(ErrorCode.INSUFFICIENT_STOCK);
        assertThat(codeOf(() -> tx.run(() -> {
            inventory.reserve(rowId, q("21"));
            return null;
        }))).isEqualTo(ErrorCode.INSUFFICIENT_STOCK);

        // Picking reserved stock carries the reservation to the destination
        tx.run(() -> inventory.move(at(a), at(b), q("50"), true, TxnType.PICK, DocRef.NONE));
        assertThat(row(b, StockStatus.AVAILABLE).get("qty_reserved")).isEqualTo(q("50.000"));
        // Shipping consumes it
        tx.run(() -> inventory.issue(at(b), q("50"), true, TxnType.SHIP, DocRef.NONE));
        assertThat(row(b, StockStatus.AVAILABLE).get("qty_on_hand")).isEqualTo(q("0.000"));
        assertThat(row(a, StockStatus.AVAILABLE).get("qty_reserved")).isEqualTo(q("30.000"));

        assertThat(codeOf(() -> tx.run(() -> {
            inventory.release(rowId, q("31"));
            return null;
        }))).isEqualTo(ErrorCode.INVALID_STATE);
        tx.run(() -> {
            inventory.release(rowId, q("30"));
            return null;
        });
        assertThat(row(a, StockStatus.AVAILABLE).get("qty_available")).isEqualTo(q("50.000"));
        // Reserve / release never write the ledger: receipt, pick, ship only
        assertThat(ledgerRows()).isEqualTo(3);
    }

    @Test
    void statusChangeMovesStockBetweenRowsOfOneLocation() {
        tx.run(() -> inventory.receive(at(a), q("10"), TxnType.RECEIPT, DocRef.NONE));
        tx.run(() -> inventory.move(at(a), at(a).withStatus(StockStatus.QUARANTINE), q("4"), false, TxnType.STATUS_CHANGE, DocRef.reason("QC")));
        assertThat(onHand(a)).isEqualByComparingTo("6");
        assertThat((BigDecimal) row(a, StockStatus.QUARANTINE).get("qty_on_hand")).isEqualByComparingTo("4");
        assertThat(jdbc.queryForObject("select from_status || '>' || to_status from inventory_transactions where product_id = ? and txn_type = 'STATUS_CHANGE'",
                String.class, product)).isEqualTo("AVAILABLE>QUARANTINE");
    }

    @Test
    void rulesAreEnforced() {
        assertThat(codeOf(() -> tx.run(() -> inventory.receive(at(a), q("1.2345"), TxnType.RECEIPT, DocRef.NONE))))
                .isEqualTo(ErrorCode.INVALID_QUANTITY);
        assertThat(codeOf(() -> tx.run(() -> inventory.receive(at(a), q("0"), TxnType.RECEIPT, DocRef.NONE))))
                .isEqualTo(ErrorCode.INVALID_QUANTITY);
        assertThat(codeOf(() -> tx.run(() -> inventory.issue(at(a), q("1"), false, TxnType.SHIP, DocRef.NONE))))
                .isEqualTo(ErrorCode.INSUFFICIENT_STOCK);

        long lotted = data.product(true);
        StockKey noLot = new StockKey(wh, a, lotted, null, StockStatus.AVAILABLE);
        assertThat(codeOf(() -> tx.run(() -> inventory.receive(noLot, q("1"), TxnType.RECEIPT, DocRef.NONE))))
                .isEqualTo(ErrorCode.LOT_REQUIRED);
        long otherLot = data.lot(product, "L-OTHER");
        StockKey wrongLot = new StockKey(wh, a, lotted, otherLot, StockStatus.AVAILABLE);
        assertThat(codeOf(() -> tx.run(() -> inventory.receive(wrongLot, q("1"), TxnType.RECEIPT, DocRef.NONE))))
                .isEqualTo(ErrorCode.INVALID_STATE);
        StockKey goodLot = new StockKey(wh, a, lotted, data.lot(lotted, "L-1"), StockStatus.AVAILABLE);
        tx.run(() -> inventory.receive(goodLot, q("5"), TxnType.RECEIPT, DocRef.NONE));

        jdbc.update("update locations set status = 'BLOCKED' where id = ?", b);
        assertThat(codeOf(() -> tx.run(() -> inventory.receive(at(b), q("1"), TxnType.RECEIPT, DocRef.NONE))))
                .isEqualTo(ErrorCode.LOCATION_BLOCKED);

        long otherWh = data.warehouse();
        StockKey foreign = new StockKey(otherWh, a, product, null, StockStatus.AVAILABLE);
        assertThat(codeOf(() -> tx.run(() -> inventory.receive(foreign, q("1"), TxnType.RECEIPT, DocRef.NONE))))
                .isEqualTo(ErrorCode.INVALID_STATE);

        // A user assigned to another warehouse may not touch this one
        TestData.signIn(data.adminId(), false, otherWh);
        assertThat(codeOf(() -> tx.run(() -> inventory.receive(at(a), q("1"), TxnType.RECEIPT, DocRef.NONE))))
                .isEqualTo(ErrorCode.WAREHOUSE_FORBIDDEN);
    }

    @Test
    void failureRollsBackStockLedgerAndDocumentNumber() {
        String counter = "select coalesce(max(last_value), 0) from document_sequences where prefix = 'GD'";
        int before = jdbc.queryForObject(counter, Integer.class);
        assertThatThrownBy(() -> tx.run(() -> {
            inventory.receive(at(a), q("10"), TxnType.RECEIPT, DocRef.NONE);
            // A later step of the same business operation fails
            throw new IllegalStateException("boom");
        })).hasMessage("boom");
        assertThat(jdbc.queryForObject("select count(*) from inventory_balances where product_id = ?", Long.class, product)).isZero();
        assertThat(ledgerRows()).isZero();
        // The rolled-back document number was not consumed, so numbering has no gap
        assertThat(jdbc.queryForObject(counter, Integer.class)).isEqualTo(before);
    }

    @Test
    void movesInOppositeDirectionsDoNotDeadlockOrLoseStock() throws Exception {
        tx.run(() -> inventory.receive(at(a), q("100"), TxnType.RECEIPT, DocRef.NONE));
        tx.run(() -> inventory.receive(at(b), q("100"), TxnType.RECEIPT, DocRef.NONE));
        long admin = data.adminId();
        int workers = 8;
        int movesEach = 10;
        List<Callable<Void>> jobs = new ArrayList<>();
        CountDownLatch start = new CountDownLatch(1);
        for (int w = 0; w < workers; w++) {
            boolean forward = w % 2 == 0;
            jobs.add(() -> {
                TestData.signIn(admin, true);
                start.await();
                for (int i = 0; i < movesEach; i++) {
                    StockKey from = forward ? at(a) : at(b);
                    tx.run(() -> inventory.move(from, forward ? at(b) : at(a), q("1"), false, TxnType.MOVE, DocRef.NONE));
                }
                return null;
            });
        }
        runAll(jobs, start);
        assertThat(onHand(a).add(onHand(b))).isEqualByComparingTo("200");
        assertThat(onHand(a)).isEqualByComparingTo("100");
        assertThat(ledgerRows()).isEqualTo(2 + workers * movesEach);
    }

    @Test
    void concurrentReservationsNeverOversell() throws Exception {
        tx.run(() -> inventory.receive(at(a), q("100"), TxnType.RECEIPT, DocRef.NONE));
        long rowId = jdbc.queryForObject("select id from inventory_balances where location_id = ? and product_id = ?", Long.class, a, product);
        long admin = data.adminId();
        AtomicInteger ok = new AtomicInteger();
        AtomicInteger refused = new AtomicInteger();
        CountDownLatch start = new CountDownLatch(1);
        List<Callable<Void>> jobs = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            jobs.add(() -> {
                TestData.signIn(admin, true);
                start.await();
                try {
                    tx.run(() -> {
                        inventory.reserve(rowId, q("15"));
                        return null;
                    });
                    ok.incrementAndGet();
                } catch (ApiException e) {
                    assertThat(e.code()).isEqualTo(ErrorCode.INSUFFICIENT_STOCK);
                    refused.incrementAndGet();
                }
                return null;
            });
        }
        runAll(jobs, start);
        assertThat(ok.get()).isEqualTo(6);
        assertThat(refused.get()).isEqualTo(4);
        assertThat(row(a, StockStatus.AVAILABLE).get("qty_reserved")).isEqualTo(q("90.000"));
    }

    @Test
    void concurrentReceiptsIntoANewKeyCreateOneRow() throws Exception {
        long admin = data.adminId();
        CountDownLatch start = new CountDownLatch(1);
        List<Callable<Void>> jobs = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            jobs.add(() -> {
                TestData.signIn(admin, true);
                start.await();
                tx.run(() -> inventory.receive(at(a), q("1"), TxnType.RECEIPT, DocRef.NONE));
                return null;
            });
        }
        runAll(jobs, start);
        assertThat(jdbc.queryForObject("select count(*) from inventory_balances where product_id = ?", Long.class, product)).isEqualTo(1);
        assertThat(onHand(a)).isEqualByComparingTo("10");
    }

    /** Starts all jobs at the same moment and rethrows the first failure. */
    private static void runAll(List<Callable<Void>> jobs, CountDownLatch start) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(jobs.size());
        try {
            List<Future<Void>> futures = jobs.stream().map(pool::submit).toList();
            start.countDown();
            for (Future<Void> f : futures) {
                f.get(60, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
