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

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public SettingsService(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public BigDecimal number(String key, Long warehouseId, BigDecimal defaultValue) {
        JsonNode v = raw(key, warehouseId);
        return v != null && v.isNumber() ? v.decimalValue() : defaultValue;
    }

    public boolean flag(String key, Long warehouseId, boolean defaultValue) {
        JsonNode v = raw(key, warehouseId);
        return v != null && v.isBoolean() ? v.booleanValue() : defaultValue;
    }

    private JsonNode raw(String key, Long warehouseId) {
        List<String> values = jdbc.queryForList("""
                select value::text from settings
                where setting_key = ? and (warehouse_id = ? or warehouse_id is null)
                order by warehouse_id nulls last limit 1
                """, String.class, key, warehouseId);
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
