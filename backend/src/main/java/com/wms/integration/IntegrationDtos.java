package com.wms.integration;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/** Requests and responses of the integration API and of its administration screens (design doc 7.4.9). */
public final class IntegrationDtos {

    private IntegrationDtos() {
    }

    public static final List<String> SCOPES = List.of("inbound:write", "outbound:write", "inventory:read");
    public static final List<String> EVENTS = List.of("inbound.received", "outbound.shipped", "outbound.cancelled", "inventory.changed");

    // ---- administration (JWT, INTEGRATION_MANAGE) ----

    public record ClientRequest(@NotBlank @Size(max = 30) @Pattern(regexp = "[A-Za-z0-9_-]+") String code,
                                @NotBlank @Size(max = 150) String name,
                                @NotEmpty List<String> scopes,
                                @NotEmpty List<Long> warehouseIds,
                                Instant expiresAt,
                                @Min(1) @Max(100000) Integer rateLimitPerMinute,
                                Long version,
                                Long ownerId) {
    }

    public record ClientView(Long id, String code, String name, Long userId, String keyPrefix, List<String> scopes,
                             List<Long> warehouseIds, boolean active, Instant expiresAt, Instant lastUsedAt,
                             Instant createdAt, Long version, int webhooks, Integer rateLimitPerMinute,
                             Long ownerId, String ownerCode) {
    }

    /** The only answer that carries the whole key: it is not stored and cannot be shown again. */
    public record ClientWithKey(ClientView client, String apiKey) {
    }

    public record WebhookRequest(@NotNull Long clientId, @NotBlank @Size(max = 500) String url,
                                 @NotEmpty List<String> events, @Size(max = 255) String description,
                                 Boolean active, Long version) {
    }

    public record WebhookView(Long id, Long clientId, String clientCode, String url, List<String> events,
                              String description, boolean active, Instant createdAt, Long version,
                              long pending, long dead, Instant lastSuccessAt) {
    }

    public record WebhookWithSecret(WebhookView webhook, String secret) {
    }

    public record DeliveryView(Long id, Long webhookId, String event, String eventId, String status, int attempts,
                               Instant createdAt, Instant nextAttemptAt, Instant lastAttemptAt, Integer responseCode,
                               String lastError, Object payload) {
    }

    // ---- integration API (X-API-Key) ----

    public record InboundLine(@NotBlank @Size(max = 50) String sku, @Size(max = 20) String uomCode,
                              @NotNull @Positive BigDecimal qty, @Size(max = 64) String lotNo, LocalDate expiryDate) {
    }

    /** ownerCode: only for an API client not bound to an owner, when the warehouse has several owners. */
    public record InboundOrderPush(@NotBlank @Size(max = 20) String warehouseCode,
                                   @Size(max = 30) String ownerCode,
                                   @NotBlank @Size(max = 64) String externalRef,
                                   @Size(max = 30) String supplierCode,
                                   String orderType,
                                   LocalDate expectedDate,
                                   @Size(max = 1000) String note,
                                   @NotEmpty @Size(max = 500) @Valid List<InboundLine> lines) {
    }

    public record OutboundLine(@NotBlank @Size(max = 50) String sku, @Size(max = 20) String uomCode,
                               @NotNull @Positive BigDecimal qty) {
    }

    public record ShipTo(@Size(max = 150) String name, @Size(max = 20) String phone, @Size(max = 500) String address) {
    }

    /** ownerCode: only for an API client not bound to an owner, when the warehouse has several owners. */
    public record OutboundOrderPush(@NotBlank @Size(max = 20) String warehouseCode,
                                    @Size(max = 30) String ownerCode,
                                    @NotBlank @Size(max = 64) String externalRef,
                                    @Size(max = 30) String customerCode,
                                    @Size(max = 30) String carrierCode,
                                    Short priority,
                                    LocalDate requiredDate,
                                    @Valid ShipTo shipTo,
                                    @Size(max = 1000) String note,
                                    @NotEmpty @Size(max = 500) @Valid List<OutboundLine> lines) {
    }

    /** created: a new document; changed: an existing draft was replaced; neither: the same content was sent again. */
    public record PushResult(Long id, String orderNo, String externalRef, String status, boolean created, boolean changed) {
    }

    /** serials: outbound only, one entry per serialised unit packed for the order (lineNo, sku, lotNo, serialNo, packageNo). */
    public record DocumentStatus(String externalRef, String orderNo, String warehouseCode, String orderType,
                                 String status, Instant updatedAt, List<Map<String, Object>> lines,
                                 List<Map<String, Object>> lots, List<Map<String, Object>> shipments,
                                 List<Map<String, Object>> serials) {
    }

    public record StockRow(String sku, String productName, String baseUom, BigDecimal onHand, BigDecimal reserved,
                           BigDecimal available, BigDecimal unavailable, Instant updatedAt) {
    }

    public record StockPage(String warehouseCode, List<StockRow> items, int page, int size, long total, Instant asOf) {
    }
}
