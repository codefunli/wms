package com.wms.portal;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/** Requests and answers of the client portal (design doc 8.33). Quantities are in the product's base unit. */
public final class PortalDtos {

    private PortalDtos() {
    }

    public record Summary(long skusInStock, long expiringLots, Map<String, Long> outbound, Map<String, Long> inbound) {
    }

    /** onHand = every status; available = sellable stock not yet reserved; held = quarantine, damaged or on hold. */
    public record StockRow(Long productId, String sku, String name, String baseUomCode, BigDecimal onHand,
                           BigDecimal reserved, BigDecimal available, BigDecimal held) {
    }

    public record LotRow(String lotNo, LocalDate expiryDate, String status, BigDecimal onHand, BigDecimal reserved) {
    }

    public record UnitRef(Long uomId, String code, BigDecimal factor) {
    }

    public record ProductRef(Long id, String sku, String name, String baseUomCode, List<UnitRef> units) {
    }

    public record PartnerRef(Long id, String code, String name) {
    }

    public record LineRequest(@NotNull Long productId, @NotNull Long uomId, @NotNull @Positive BigDecimal qty,
                              @Size(max = 64) String lotNo, LocalDate expiryDate) {
    }

    /** An order to ship to the client's customer: sent to the warehouse at once (confirmed). */
    public record OutboundRequest(@NotNull Long warehouseId,
                                  Long customerId,
                                  Long carrierId,
                                  @Size(max = 64) String externalRef,
                                  LocalDate requiredDate,
                                  @Size(max = 150) String shipToName,
                                  @Size(max = 20) String shipToPhone,
                                  String shipToAddress,
                                  String note,
                                  @NotEmpty @Valid List<LineRequest> lines) {
    }

    /** Advance notice of goods the client sends to the warehouse (ASN). */
    public record InboundRequest(@NotNull Long warehouseId,
                                 Long supplierId,
                                 @Size(max = 64) String externalRef,
                                 LocalDate expectedDate,
                                 String note,
                                 @NotEmpty @Valid List<LineRequest> lines) {
    }

    public record ReportRef(String code, String title, String description) {
    }
}
