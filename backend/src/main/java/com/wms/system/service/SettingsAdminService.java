package com.wms.system.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.wms.auth.service.CurrentUser;
import com.wms.common.error.ApiException;
import com.wms.common.error.ErrorCode;
import com.wms.common.i18n.Messages;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import static com.wms.system.service.SettingsService.*;

/**
 * Settings screen (SYS-04): the known keys with type, default and limits, the global value and a warehouse's override.
 * Only keys of this registry can be written, and values are checked against their type and limits.
 */
@Service
public class SettingsAdminService {

    public enum Type { NUMBER, BOOLEAN, CHOICE, TEXT }

    /** One known setting; perWarehouse = false for keys that only have a global value. */
    public record Definition(String key, String group, Type type, Object defaultValue, BigDecimal min, BigDecimal max,
                             List<String> options, boolean perWarehouse, boolean perOwner) {

        Definition(String key, String group, Type type, Object defaultValue, BigDecimal min, BigDecimal max,
                   List<String> options, boolean perWarehouse) {
            this(key, group, type, defaultValue, min, max, options, perWarehouse, false);
        }

        /** The same definition, also settable per owner (client). */
        Definition owned() {
            return new Definition(key, group, type, defaultValue, min, max, options, perWarehouse, true);
        }
    }

    public record SettingView(String key, String group, String label, String help, Type type, Object defaultValue,
                              BigDecimal min, BigDecimal max, List<String> options, boolean perWarehouse,
                              JsonNode globalValue, JsonNode warehouseValue, JsonNode effectiveValue,
                              boolean perOwner, JsonNode ownerValue) {
    }

    /** ownerId: the values are that owner's own (warehouseId must then be left out). */
    public record SettingsUpdate(Long warehouseId, Map<String, JsonNode> values, Long ownerId) {
    }

    private static final BigDecimal ZERO = BigDecimal.ZERO;
    private static final BigDecimal HUNDRED = new BigDecimal("100");

    // Order here is the order on screen; defaults match the callers' defaults (design doc 8.13)
    public static final List<Definition> DEFINITIONS = List.of(
            num(OVER_RECEIPT_PERCENT, "inbound", 0, ZERO, HUNDRED).owned(),
            num(MIN_SHELF_LIFE_PERCENT, "inbound", 70, ZERO, HUNDRED).owned(),
            flag(ALLOW_MIXED_LOTS, "putaway", true),
            flag(ALLOW_MIXED_PRODUCTS, "putaway", false),
            choice(OUT_DEFAULT_STRATEGY, "outbound", "FIFO", List.of("FIFO", "FEFO", "LIFO")).owned(),
            num(OUT_MIN_REMAINING_SHELF_DAYS, "outbound", 30, ZERO, new BigDecimal("3650")).owned(),
            flag(OUT_ALLOW_LOT_SUBSTITUTION, "outbound", true).owned(),
            flag(OUT_ALLOW_PARTIAL_SHIPMENT, "outbound", false).owned(),
            flag(OUT_REQUIRE_PACKAGE_WEIGHT, "outbound", false),
            flag(OUT_SERIAL_AT_PICK, "outbound", true),
            flag(OUT_FULL_PALLET_FIRST, "outbound", true),
            new Definition(GS1_COMPANY_PREFIX, "outbound", Type.TEXT, "", null, null, null, false),
            new Definition(OUT_PACKING_LOCATION_CODE, "outbound", Type.TEXT, "PACK-01", null, null, null, true),
            num(WAVE_MAX_ORDERS, "outbound", 30, BigDecimal.ONE, new BigDecimal("500")),
            num(CLUSTER_MAX_ORDERS, "outbound", 12, new BigDecimal("2"), new BigDecimal("60")),
            flag(COUNT_BLIND_DEFAULT, "count", true),
            flag(COUNT_FREEZE_LOCATIONS, "count", false),
            num(COUNT_RECOUNT_QTY, "count", 0, ZERO, null),
            num(COUNT_RECOUNT_PERCENT, "count", 5, ZERO, HUNDRED),
            num(COUNT_AUTO_APPROVE_QTY, "count", 0, ZERO, null),
            flag(COUNT_SPOT_ON_SHORT_PICK, "count", true),
            num(REPLENISH_INTERVAL_MINUTES, "replenish", 30, ZERO, new BigDecimal("1440")),
            flag(REPLENISH_ROUND_TO_CASE, "replenish", true),
            num(ABC_PERIOD_DAYS, "abc", 90, BigDecimal.ONE, new BigDecimal("730")),
            choice(ABC_BASIS, "abc", "LINES", List.of("LINES", "QTY")),
            num(ABC_A_PERCENT, "abc", 80, BigDecimal.ONE, HUNDRED),
            num(ABC_B_PERCENT, "abc", 95, BigDecimal.ONE, HUNDRED),
            num(ALERT_EXPIRING_DAYS, "alert", 60, BigDecimal.ONE, new BigDecimal("3650")),
            num(ALERT_SLOW_MOVING_DAYS, "alert", 90, BigDecimal.ONE, new BigDecimal("3650")),
            new Definition(AUTH_MAX_FAILED_LOGINS, "auth", Type.NUMBER, 5, BigDecimal.ONE, new BigDecimal("20"), null, false),
            new Definition(AUTH_PASSWORD_MIN_LENGTH, "auth", Type.NUMBER, 8, new BigDecimal("6"), new BigDecimal("64"), null, false),
            new Definition(AUTH_REFRESH_TTL_HOURS, "auth", Type.NUMBER, 168, BigDecimal.ONE, new BigDecimal("2160"), null, false),
            new Definition(AUTH_PDA_REFRESH_TTL_HOURS, "auth", Type.NUMBER, 12, BigDecimal.ONE, new BigDecimal("168"), null, false),
            new Definition(AUTH_PDA_LOCK_MINUTES, "auth", Type.NUMBER, 10, BigDecimal.ZERO, new BigDecimal("240"), null, false),
            new Definition(AUTH_MAX_PIN_ATTEMPTS, "auth", Type.NUMBER, 5, BigDecimal.ONE, new BigDecimal("10"), null, false),
            new Definition(INTEGRATION_RATE_LIMIT, "integration", Type.NUMBER, 600, BigDecimal.ONE, new BigDecimal("100000"), null, false));

    private static final Map<String, Definition> BY_KEY = new HashMap<>();

    static {
        DEFINITIONS.forEach(d -> BY_KEY.put(d.key(), d));
    }

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final Messages messages;
    private final AuditService audit;

    public SettingsAdminService(JdbcTemplate jdbc, ObjectMapper json, Messages messages, AuditService audit) {
        this.jdbc = jdbc;
        this.json = json;
        this.messages = messages;
        this.audit = audit;
    }

    /** Every known key with its global value and, when warehouseId is given, that warehouse's override. */
    @Transactional(readOnly = true)
    public List<SettingView> list(Long warehouseId) {
        return list(warehouseId, null);
    }

    /** As {@link #list(Long)}, plus the owner's own values when ownerId is given (effective = owner > warehouse > global). */
    @Transactional(readOnly = true)
    public List<SettingView> list(Long warehouseId, Long ownerId) {
        if (warehouseId != null) {
            CurrentUser.requireWarehouse(warehouseId);
        }
        Map<String, JsonNode> global = values(null, null);
        Map<String, JsonNode> local = warehouseId == null ? Map.of() : values(warehouseId, null);
        Map<String, JsonNode> owned = ownerId == null ? Map.of() : values(null, ownerId);
        List<SettingView> out = new ArrayList<>();
        for (Definition d : DEFINITIONS) {
            JsonNode g = global.get(d.key());
            JsonNode w = d.perWarehouse() ? local.get(d.key()) : null;
            JsonNode o = d.perOwner() ? owned.get(d.key()) : null;
            JsonNode eff = o != null ? o : w != null ? w : g != null ? g : json.valueToTree(d.defaultValue());
            out.add(new SettingView(d.key(), d.group(), messages.get("setting." + d.key()), messages.get("setting." + d.key() + ".help"),
                    d.type(), d.defaultValue(), d.min(), d.max(), d.options(), d.perWarehouse(), g, w, eff, d.perOwner(), o));
        }
        return out;
    }

    /**
     * Writes values for the global scope (warehouseId null) or one warehouse. A JSON null removes the value, so the
     * warehouse falls back to the global value and the global value to the default. Each change is audited.
     */
    @Transactional
    public List<SettingView> update(SettingsUpdate body) {
        Long wh = body.warehouseId();
        Long owner = body.ownerId();
        if (wh != null) {
            CurrentUser.requireWarehouse(wh);
        }
        if (owner != null && wh != null) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "warehouseId");
        }
        if (owner != null && jdbc.queryForObject("select count(*) from owners where id = ?", Integer.class, owner) == 0) {
            throw ApiException.notFound("owner", owner);
        }
        Map<String, JsonNode> before = values(wh, owner);
        for (var e : body.values().entrySet()) {
            Definition d = BY_KEY.get(e.getKey());
            if (d == null) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, e.getKey());
            }
            if (owner != null && !d.perOwner()) {
                throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.settingNotPerOwner", messages.get("setting." + d.key())));
            }
            if (wh != null && !d.perWarehouse()) {
                throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.settingGlobalOnly", messages.get("setting." + d.key())));
            }
            JsonNode v = e.getValue() == null || e.getValue().isNull() ? null : check(d, e.getValue());
            JsonNode old = before.get(d.key());
            if (v == null ? old == null : v.equals(old)) {
                continue;
            }
            if (v == null) {
                jdbc.update("delete from settings where setting_key = ? and warehouse_id is not distinct from ? and owner_id is not distinct from ?",
                        d.key(), wh, owner);
            } else {
                int n = jdbc.update("update settings set value = ?::jsonb, updated_at = now(), updated_by = ? where setting_key = ? and warehouse_id is not distinct from ? and owner_id is not distinct from ?",
                        v.toString(), CurrentUser.idOrNull(), d.key(), wh, owner);
                if (n == 0) {
                    jdbc.update("insert into settings (setting_key, warehouse_id, owner_id, value, created_by) values (?, ?, ?, ?::jsonb, ?)",
                            d.key(), wh, owner, v.toString(), CurrentUser.idOrNull());
                }
            }
            Map<String, Object> oldLog = new LinkedHashMap<>();
            oldLog.put("key", d.key());
            oldLog.put("warehouseId", wh);
            oldLog.put("ownerId", owner);
            oldLog.put("value", old);
            Map<String, Object> newLog = new LinkedHashMap<>(oldLog);
            newLog.put("value", v);
            audit.log("UPDATE", "SETTING", wh, oldLog, newLog);
        }
        return list(wh, owner);
    }

    private JsonNode check(Definition d, JsonNode v) {
        String label = messages.get("setting." + d.key());
        switch (d.type()) {
            case BOOLEAN -> {
                if (!v.isBoolean()) {
                    throw new ApiException(ErrorCode.VALIDATION_ERROR, label);
                }
            }
            case NUMBER -> {
                if (!v.isNumber()) {
                    throw new ApiException(ErrorCode.VALIDATION_ERROR, label);
                }
                BigDecimal n = v.decimalValue();
                if ((d.min() != null && n.compareTo(d.min()) < 0) || (d.max() != null && n.compareTo(d.max()) > 0)) {
                    throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.settingRange", label,
                            d.min() == null ? "" : d.min().toPlainString(), d.max() == null ? "∞" : d.max().toPlainString()));
                }
            }
            case CHOICE -> {
                if (!v.isTextual() || !d.options().contains(v.textValue())) {
                    throw new ApiException(ErrorCode.VALIDATION_ERROR, label);
                }
            }
            case TEXT -> {
                if (!v.isTextual() || v.textValue().isBlank() || v.textValue().length() > 100) {
                    throw new ApiException(ErrorCode.VALIDATION_ERROR, label);
                }
                // A GS1 company prefix has 6 to 12 digits (the SSCC adds the serial reference to 16 digits)
                if (GS1_COMPANY_PREFIX.equals(d.key()) && !v.textValue().trim().matches("\\d{6,12}")) {
                    throw new ApiException(ErrorCode.VALIDATION_ERROR, label);
                }
                return JsonNodeFactory.instance.textNode(v.textValue().trim());
            }
        }
        return v;
    }

    private Map<String, JsonNode> values(Long warehouseId, Long ownerId) {
        Map<String, JsonNode> out = new HashMap<>();
        jdbc.query("select setting_key, value::text from settings where warehouse_id is not distinct from ? and owner_id is not distinct from ?", rs -> {
            try {
                out.put(rs.getString(1), json.readTree(rs.getString(2)));
            } catch (Exception e) {
                // A value that is not JSON is ignored like a missing one
            }
        }, warehouseId, ownerId);
        return out;
    }

    private static Definition num(String key, String group, int def, BigDecimal min, BigDecimal max) {
        return new Definition(key, group, Type.NUMBER, def, min, max, null, true);
    }

    private static Definition flag(String key, String group, boolean def) {
        return new Definition(key, group, Type.BOOLEAN, def, null, null, null, true);
    }

    private static Definition choice(String key, String group, String def, List<String> options) {
        return new Definition(key, group, Type.CHOICE, def, null, null, options, true);
    }
}
