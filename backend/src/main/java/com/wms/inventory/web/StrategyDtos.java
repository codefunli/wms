package com.wms.inventory.web;

import com.wms.inventory.domain.AbcClass;
import com.wms.inventory.domain.PutawayMethod;
import com.wms.inventory.domain.StockStatus;
import com.wms.inventory.service.PutawayService.Suggestion;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.List;

/** Requests and views of the putaway strategy screens (design doc 8.4). */
public final class StrategyDtos {

    private StrategyDtos() {
    }

    public record PutawayRuleRequest(@NotNull Long warehouseId, @NotNull @Min(0) @Max(9999) Integer seq,
                                     @NotBlank @Size(max = 100) String name, Long productId, Long categoryId,
                                     AbcClass abcClass, StockStatus stockStatus, Long targetZoneId,
                                     @NotNull PutawayMethod method, @Min(1) @Max(100) Integer maxFillPercent,
                                     Boolean allowMixedProducts, Boolean allowMixedLots, Boolean active, Long version) {
    }

    public record PutawayRuleView(Long id, Long warehouseId, Integer seq, String name, Long productId, String sku,
                                  Long categoryId, String categoryName, AbcClass abcClass, StockStatus stockStatus,
                                  Long targetZoneId, String targetZoneCode, PutawayMethod method, Integer maxFillPercent,
                                  Boolean allowMixedProducts, Boolean allowMixedLots, Boolean active, Long version) {
    }

    public record RuleRef(Long id, Integer seq, String name, PutawayMethod method) {
    }

    /** Result of "test a product": the rules that match and the locations suggested, best first. */
    public record PutawaySimulation(List<RuleRef> matchedRules, List<Suggestion> suggestions) {
    }

    public record PickFaceRequest(@NotNull Long warehouseId, @NotNull Long productId, @NotNull Long locationId,
                                  @PositiveOrZero BigDecimal minQty, @PositiveOrZero BigDecimal maxQty,
                                  @Min(1) @Max(99) Integer priority) {
    }

    public record PickFaceView(Long id, Long warehouseId, Long productId, String sku, String productName, Long locationId,
                               String locationCode, BigDecimal minQty, BigDecimal maxQty, Integer priority) {
    }
}
