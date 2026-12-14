package com.wms.system.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Reads system settings (design doc 8.13). A per-warehouse row wins over the global row (warehouse_id NULL);
 * without either the caller's default applies. Values are stored as JSON.
 */
@Service
public class SettingsService {

    public static final String OVER_RECEIPT_PERCENT = "inbound.overReceiptPercent";
    public static final String MIN_SHELF_LIFE_PERCENT = "inbound.minShelfLifePercent";
    public static final String ALLOW_MIXED_LOTS = "putaway.allowMixedLots";
    public static final String ALLOW_MIXED_PRODUCTS = "putaway.allowMixedProducts";
    public static final String ABC_PERIOD_DAYS = "abc.periodDays";
    public static final String ABC_A_PERCENT = "abc.aPercent";
    public static final String ABC_B_PERCENT = "abc.bPercent";
    public static final String ABC_BASIS = "abc.basis";
    public static final String OUT_DEFAULT_STRATEGY = "outbound.defaultStrategy";
    public static final String OUT_MIN_REMAINING_SHELF_DAYS = "outbound.minRemainingShelfLifeDays";
    public static final String OUT_ALLOW_LOT_SUBSTITUTION = "outbound.allowLotSubstitution";
    public static final String OUT_ALLOW_PARTIAL_SHIPMENT = "outbound.allowPartialShipment";
    public static final String OUT_REQUIRE_PACKAGE_WEIGHT = "outbound.requirePackageWeight";
    public static final String OUT_SERIAL_AT_PICK = "outbound.serialAtPick";
    public static final String OUT_FULL_PALLET_FIRST = "outbound.fullPalletFirst";
    public static final String GS1_COMPANY_PREFIX = "outbound.gs1CompanyPrefix";
    public static final String OUT_PACKING_LOCATION_CODE = "outbound.packingLocationCode";
    public static final String WAVE_MAX_ORDERS = "wave.maxOrders";
    public static final String CLUSTER_MAX_ORDERS = "wave.clusterMaxOrders";
    public static final String COUNT_BLIND_DEFAULT = "count.blindDefault";
    public static final String COUNT_FREEZE_LOCATIONS = "count.freezeLocations";
    public static final String COUNT_RECOUNT_QTY = "count.recountQty";
    public static final String COUNT_RECOUNT_PERCENT = "count.recountPercent";
    public static final String COUNT_AUTO_APPROVE_QTY = "count.autoApproveQty";
    public static final String COUNT_SPOT_ON_SHORT_PICK = "count.spotOnShortPick";
    public static final String ALERT_EXPIRING_DAYS = "alert.expiringDays";
    public static final String ALERT_SLOW_MOVING_DAYS = "alert.slowMovingDays";
    public static final String AUTH_MAX_FAILED_LOGINS = "auth.maxFailedLogins";
    public static final String AUTH_PASSWORD_MIN_LENGTH = "auth.passwordMinLength";
    public static final String AUTH_REFRESH_TTL_HOURS = "auth.refreshTtlHours";
    public static final String AUTH_PDA_REFRESH_TTL_HOURS = "auth.pdaRefreshTtlHours";
    public static final String AUTH_PDA_LOCK_MINUTES = "auth.pdaLockMinutes";
    public static final String AUTH_MAX_PIN_ATTEMPTS = "auth.maxPinAttempts";
    public static final String INTEGRATION_RATE_LIMIT = "integration.rateLimitPerMinute";
    public static final String REPLENISH_INTERVAL_MINUTES = "replenish.intervalMinutes";
    public static final String REPLENISH_ROUND_TO_CASE = "replenish.roundToCase";

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public SettingsService(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public BigDecimal number(String key, Long warehouseId, BigDecimal defaultValue) {
        return number(key, warehouseId, null, defaultValue);
    }

    /** With an owner: the owner's own value wins over the warehouse's and the global one (design doc 8.32). */
    public BigDecimal number(String key, Long warehouseId, Long ownerId, BigDecimal defaultValue) {
        JsonNode v = raw(key, warehouseId, ownerId);
        return v != null && v.isNumber() ? v.decimalValue() : defaultValue;
    }

    public boolean flag(String key, Long warehouseId, boolean defaultValue) {
        return flag(key, warehouseId, null, defaultValue);
    }

    public boolean flag(String key, Long warehouseId, Long ownerId, boolean defaultValue) {
        JsonNode v = raw(key, warehouseId, ownerId);
        return v != null && v.isBoolean() ? v.booleanValue() : defaultValue;
    }

    public String text(String key, Long warehouseId, String defaultValue) {
        return text(key, warehouseId, null, defaultValue);
    }

    public String text(String key, Long warehouseId, Long ownerId, String defaultValue) {
        JsonNode v = raw(key, warehouseId, ownerId);
        return v != null && v.isTextual() ? v.textValue() : defaultValue;
    }

    private JsonNode raw(String key, Long warehouseId, Long ownerId) {
        // Owner rows carry no warehouse; warehouse and global rows carry no owner
        List<String> values = jdbc.queryForList("""
                select value::text from settings
                where setting_key = ?
                  and ((owner_id is null and (warehouse_id = ? or warehouse_id is null)) or (owner_id = ? and warehouse_id is null))
                order by owner_id nulls last, warehouse_id nulls last limit 1
                """, String.class, key, warehouseId, ownerId);
        if (values.isEmpty()) {
            return null;
        }
        try {
            return json.readTree(values.get(0));
        } catch (Exception e) {
            return null;
        }
    }
}
