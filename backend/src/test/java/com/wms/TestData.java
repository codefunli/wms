package com.wms;

import com.wms.auth.service.AuthenticatedUser;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * Fixture rows inserted with plain SQL. Every call uses fresh codes, because all test classes share one
 * embedded database.
 */
public final class TestData {

    private static final AtomicInteger SEQ = new AtomicInteger();

    private final JdbcTemplate jdbc;
    public final String tag = "T" + System.nanoTime() % 1_000_000 + "_" + SEQ.incrementAndGet();

    public TestData(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public long warehouse() {
        return id("insert into warehouses (code, name) values (?, ?) returning id", "WH" + tag + "_" + SEQ.incrementAndGet(), "Kho " + tag);
    }

    public long zone(long warehouseId) {
        return id("insert into zones (warehouse_id, code, zone_type) values (?, ?, 'STORAGE') returning id",
                warehouseId, "Z" + tag + "_" + SEQ.incrementAndGet());
    }

    public long location(long warehouseId, long zoneId, String code) {
        return id("insert into locations (warehouse_id, zone_id, code) values (?, ?, ?) returning id",
                warehouseId, zoneId, code);
    }

    public long uom() {
        return id("insert into uoms (code, name) values (?, 'Cái') returning id", "U" + tag + SEQ.incrementAndGet());
    }

    public long product(boolean trackLot) {
        return id("insert into products (owner_id, sku, name, base_uom_id, track_lot) values ((select id from owners where code = 'DEFAULT'), ?, ?, ?, ?) returning id",
                "SKU" + tag + "_" + SEQ.incrementAndGet(), "Sản phẩm " + tag, uom(), trackLot);
    }

    public long lot(long productId, String lotNo) {
        return id("insert into lots (product_id, lot_no, expiry_date) values (?, ?, current_date + 90) returning id",
                productId, lotNo);
    }

    public String sku(long productId) {
        return jdbc.queryForObject("select sku from products where id = ?", String.class, productId);
    }

    public long adminId() {
        return jdbc.queryForObject("select id from users where username = 'admin'", Long.class);
    }

    private long id(String sql, Object... args) {
        return jdbc.queryForObject(sql, Long.class, args);
    }

    /** Puts a user into the security context of the current thread, as the JWT filter would. */
    public static void signIn(long userId, boolean allWarehouses, Long... warehouseIds) {
        var user = new AuthenticatedUser(userId, "test", Set.of(), Set.of(warehouseIds), allWarehouses);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(user, null, List.of()));
    }
}
