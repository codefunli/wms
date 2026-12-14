package com.wms.outbound.web;

import com.wms.outbound.domain.AllocationStrategy;
import com.wms.outbound.domain.OutboundOrderStatus;
import com.wms.outbound.domain.OutboundOrderType;
import com.wms.outbound.domain.ShipmentStatus;
import com.wms.outbound.domain.WaveStatus;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

public final class OutboundDtos {

    private OutboundDtos() {
    }

    // ---------- orders

    public record OrderLineRequest(@NotNull Long productId,
                                   @NotNull Long uomId,
                                   @NotNull @Positive BigDecimal orderedQty) {
    }

    /** ownerId may be left out: it is then the owner of the lines' products (or the only owner). */
    public record OrderRequest(@NotNull Long warehouseId,
                               Long ownerId,
                               Long customerId,
                               Long carrierId,
                               OutboundOrderType orderType,
                               @Size(max = 64) String externalRef,
                               @Min(1) @Max(9) Short priority,
                               LocalDate requiredDate,
                               @Size(max = 150) String shipToName,
                               @Size(max = 20) String shipToPhone,
                               String shipToAddress,
                               String note,
                               Long version,
                               @NotEmpty @Valid List<OrderLineRequest> lines) {
    }

    /** All quantities except orderedQty are in the product's base unit. */
    public record OrderLineView(Long id, Integer lineNo, Long productId, String sku, String productName,
                                Long uomId, String uomCode, String baseUomCode, BigDecimal conversionFactor,
                                BigDecimal orderedQty, BigDecimal orderedBaseQty, BigDecimal allocatedQty,
                                BigDecimal pickedQty, BigDecimal packedQty, BigDecimal shippedQty, BigDecimal shortQty) {
    }

    public record OrderView(Long id, String orderNo, OutboundOrderStatus status, Long version, Long warehouseId,
                            String warehouseCode, Long customerId, String customerName, Long carrierId, String carrierName,
                            Long waveId, String waveNo, OutboundOrderType orderType, String externalRef, Short priority,
                            LocalDate requiredDate, String shipToName, String shipToPhone, String shipToAddress,
                            String note, Instant createdAt, List<OrderLineView> lines, List<String> actions, Long ownerId, String ownerCode) {
    }

    public record OrderSummary(Long id, String orderNo, OutboundOrderStatus status, OutboundOrderType orderType,
                               Long warehouseId, String warehouseCode, String customerName, String carrierName,
                               String externalRef, Short priority, LocalDate requiredDate, String waveNo,
                               Instant createdAt, int lineCount, int allocatedPercent, int pickedPercent, Long ownerId, String ownerCode) {
    }

    public record ReservationView(Long id, Long lineId, Integer lineNo, String sku, Long locationId, String locationCode,
                                  Long lotId, String lotNo, LocalDate expiryDate, BigDecimal qty, String status) {
    }

    // ---------- allocation

    public record AllocateRequest(Long version, AllocationStrategy strategy, boolean allowPartial) {
    }

    public record BulkAllocateRequest(@NotEmpty List<Long> orderIds, AllocationStrategy strategy, boolean allowPartial) {
    }

    public record AllocationLine(Long lineId, Integer lineNo, String sku, BigDecimal orderedQty,
                                 BigDecimal allocatedQty, BigDecimal shortQty, List<ReservationView> reservations,
                                 String ruleName) {
    }

    public record AllocationRuleRequest(@NotNull Long warehouseId, @NotNull @jakarta.validation.constraints.Min(0) Integer seq,
                                        @jakarta.validation.constraints.NotBlank @Size(max = 100) String name, Long customerId,
                                        Long productId, Long categoryId, OutboundOrderType orderType,
                                        @NotNull AllocationStrategy rotation,
                                        com.wms.outbound.domain.AllocationLocationOrder locationOrder, Long sourceZoneId,
                                        @PositiveOrZero Integer minShelfLifeDays,
                                        @jakarta.validation.constraints.Max(100) @PositiveOrZero Integer minShelfLifePercent,
                                        Boolean singleLot, Boolean active, Long version) {
    }

    public record AllocationRuleView(Long id, Long warehouseId, Integer seq, String name, Long customerId, String customerName,
                                     Long productId, String sku, Long categoryId, String categoryName,
                                     OutboundOrderType orderType, AllocationStrategy rotation,
                                     com.wms.outbound.domain.AllocationLocationOrder locationOrder, Long sourceZoneId,
                                     String sourceZoneCode, Integer minShelfLifeDays, Integer minShelfLifePercent,
                                     Boolean singleLot, Boolean active, Long version) {
    }

    /** One balance row an allocation would use, in the order the strategy takes them. */
    public record PreviewRow(Long balanceId, Long locationId, String locationCode, String zoneType, Long lotId, String lotNo,
                             LocalDate expiryDate, BigDecimal available, BigDecimal take) {
    }

    /** Dry run of the allocation strategy for one product: the rule that applies and the rows it would take. */
    public record AllocationPreview(Long ruleId, String ruleName, AllocationStrategy rotation,
                                    com.wms.outbound.domain.AllocationLocationOrder locationOrder, LocalDate minExpiryDate,
                                    Long sourceZoneId, boolean singleLot, BigDecimal requestedQty, BigDecimal coveredQty,
                                    List<PreviewRow> rows) {
    }

    public record AllocationResult(Long orderId, String orderNo, OutboundOrderStatus status, Long version,
                                   boolean fullyAllocated, List<AllocationLine> lines) {
    }

    /** One entry per order of a bulk allocation; a failed order does not stop the others. */
    public record BulkAllocationItem(Long orderId, String orderNo, boolean ok, Boolean fullyAllocated,
                                     String errorCode, String errorMessage) {
    }

    // ---------- waves

    /** pickMethod: DISCRETE (default) picks order by order; BATCH picks all orders together, then sorts them. */
    public record WaveRequest(@NotNull Long warehouseId, @NotEmpty List<Long> orderIds, com.wms.outbound.domain.PickMethod pickMethod) {
    }

    public record WaveView(Long id, String waveNo, Long warehouseId, WaveStatus status,
                           com.wms.outbound.domain.PickMethod pickMethod, Long version, Instant releasedAt,
                           Instant createdAt, int orderCount, int taskCount, int tasksDone, List<OrderSummary> orders) {
    }

    public record ReleaseResult(Long waveId, String waveNo, int tasksCreated, List<Long> taskIds) {
    }

    // ---------- picking

    /** serials: one per unit found, for a serial-tracked product when outbound.serialAtPick is on. */
    public record ShortRequest(Long version, @NotNull @PositiveOrZero BigDecimal pickedQty,
                               @jakarta.validation.constraints.Size(max = 1000) List<String> serials) {
    }

    public record ShortResult(Long taskId, BigDecimal pickedQty, BigDecimal missingQty, BigDecimal heldQty,
                              BigDecimal reallocatedQty, BigDecimal shortQty, List<Long> newTaskIds) {
    }

    // ---------- packing

    /** pickedSerials: serials scanned at picking and not packed yet; the packer must pack exactly these. */
    public record PackingLine(Long lineId, Integer lineNo, Long productId, String sku, String productName,
                              String baseUomCode, BigDecimal orderedQty, BigDecimal pickedQty, BigDecimal packedQty,
                              BigDecimal toPackQty, boolean trackSerial, List<String> pickedSerials) {
    }

    public record PackageItemView(Long id, Long lineId, Long productId, String sku, String productName, Long lotId,
                                  String lotNo, BigDecimal qty, List<String> serials) {
    }

    /** lpnNo: set when the package is a pallet shipped whole (design doc 8.26); packageNo is then its SSCC or LPN code. */
    public record PackageView(Long id, String packageNo, Long orderId, String orderNo, Long shipmentId, String shipmentNo,
                              boolean closed, BigDecimal weightKg, Instant packedAt, String packedByName,
                              List<PackageItemView> items, Long lpnId, String lpnNo) {
    }

    /** A pallet picked whole for the order, waiting at the packing location to be packed as one package. */
    public record PalletView(Long lpnId, String lpnNo, String sscc, String locationCode, BigDecimal totalQty, int productCount) {
    }

    /** Pick a whole pallet on a PICK task: the bin scanned, then the pallet label (LPN code or SSCC). */
    public record LpnPickRequest(Long version, @NotBlank @Size(max = 40) String scannedLocation,
                                 @NotBlank @Size(max = 64) String lpnCode) {
    }

    public record LpnPickResult(Long lpnId, String lpnNo, BigDecimal qty, List<Long> taskIds) {
    }

    /** Pack a pallet picked whole for the order as one package (closed at once). */
    public record PalletPackRequest(@NotBlank @Size(max = 64) String lpnCode, @Positive BigDecimal weightKg) {
    }

    public record PackingView(Long orderId, String orderNo, OutboundOrderStatus status, Long version, String customerName,
                              String carrierName, String shipToName, String shipToAddress, boolean complete,
                              List<PackingLine> lines, List<PackageView> packages, List<PalletView> pallets) {
    }

    /** serials: one per unit, required for products with track_serial (design doc 8.25). */
    public record PackScanRequest(@NotBlank @Size(max = 120) String barcode, @Positive BigDecimal qty,
                                  @Size(max = 64) String lotNo, @Size(max = 500) List<@Size(max = 64) String> serials) {
    }

    public record ClosePackageRequest(@Positive BigDecimal weightKg) {
    }

    // ---------- shipments

    public record ShipmentRequest(@NotNull Long warehouseId, Long carrierId, @Size(max = 100) String trackingNo) {
    }

    public record ShipmentUpdateRequest(Long version, Long carrierId, @Size(max = 100) String trackingNo) {
    }

    public record AddPackagesRequest(List<Long> packageIds, List<@NotBlank String> packageNos) {
    }

    public record ShipRequest(Long version, @Size(max = 100) String trackingNo) {
    }

    public record ShipmentOrder(Long id, String orderNo, OutboundOrderStatus status, String customerName,
                                int packageCount, int packagesOnShipment) {
    }

    public record ShipmentView(Long id, String shipmentNo, Long warehouseId, ShipmentStatus status, Long version,
                               Long carrierId, String carrierName, String trackingNo, Instant shippedAt,
                               String shippedByName, Instant createdAt, int packageCount, BigDecimal totalWeightKg,
                               List<ShipmentOrder> orders, List<PackageView> packages) {
    }

    public record ShipmentSummary(Long id, String shipmentNo, ShipmentStatus status, String carrierName, String trackingNo,
                                  int packageCount, int orderCount, Instant shippedAt, Instant createdAt) {
    }
}
