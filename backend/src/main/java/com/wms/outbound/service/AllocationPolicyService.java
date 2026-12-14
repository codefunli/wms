package com.wms.outbound.service;

import com.wms.common.data.Specs;
import com.wms.masterdata.domain.Product;
import com.wms.masterdata.service.CategoryTree;
import com.wms.outbound.domain.AllocationLocationOrder;
import com.wms.outbound.domain.AllocationRule;
import com.wms.outbound.domain.AllocationStrategy;
import com.wms.outbound.domain.OutboundOrderType;
import com.wms.outbound.repository.AllocationRuleRepository;
import com.wms.system.service.SettingsService;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Allocation strategy (design doc 8.5): resolves which allocation_rules row applies to an order line and turns it
 * into the parameters of the allocation query. The first active rule (by seq) whose non-empty conditions all match
 * customer, product, category tree and order type wins; without one, the built-in default applies.
 */
@Service
@Transactional(readOnly = true)
public class AllocationPolicyService {

    /**
     * Effective allocation parameters for one line. ruleId / ruleName are null for the built-in default.
     * minExpiry is the earliest expiry date a lot may have to be allocated.
     */
    public record Policy(Long ruleId, String ruleName, AllocationStrategy rotation, AllocationLocationOrder locationOrder,
                         LocalDate minExpiry, Long sourceZoneId, boolean singleLot) {
    }

    private final AllocationRuleRepository rules;
    private final CategoryTree categories;
    private final SettingsService settings;

    public AllocationPolicyService(AllocationRuleRepository rules, CategoryTree categories, SettingsService settings) {
        this.rules = rules;
        this.categories = categories;
        this.settings = settings;
    }

    public AllocationRule matchingRule(Long warehouseId, Product p, Long customerId, OutboundOrderType orderType) {
        Set<Long> cats = categories.selfAndAncestors(p.getCategoryId());
        return rules.findAll(Specs.<AllocationRule>eq("warehouseId", warehouseId).and(Specs.eq("isActive", true)),
                        Sort.by("seq", "id")).stream()
                .filter(r -> r.getCustomerId() == null || r.getCustomerId().equals(customerId))
                .filter(r -> r.getProductId() == null || r.getProductId().equals(p.getId()))
                .filter(r -> r.getCategoryId() == null || cats.contains(r.getCategoryId()))
                .filter(r -> r.getOrderType() == null || r.getOrderType() == orderType)
                .findFirst().orElse(null);
    }

    /**
     * Policy for a line. A rotation given in the request (planner override) wins over the rule; the shelf-life
     * threshold is the stricter of the day and percent conditions.
     */
    public Policy policy(Long warehouseId, Product p, Long customerId, OutboundOrderType orderType, AllocationStrategy requested) {
        AllocationRule r = matchingRule(warehouseId, p, customerId, orderType);
        AllocationStrategy rotation = requested != null ? requested
                : r != null ? r.getRotation()
                : Boolean.TRUE.equals(p.getTrackExpiry()) ? AllocationStrategy.FEFO
                : AllocationStrategy.valueOf(settings.text(SettingsService.OUT_DEFAULT_STRATEGY, warehouseId, p.getOwnerId(), "FIFO"));
        long days = r != null && r.getMinShelfLifeDays() != null ? r.getMinShelfLifeDays()
                : settings.number(SettingsService.OUT_MIN_REMAINING_SHELF_DAYS, warehouseId, p.getOwnerId(), BigDecimal.valueOf(30)).longValue();
        if (r != null && r.getMinShelfLifePercent() != null && p.getShelfLifeDays() != null) {
            // e.g. 2/3 rule of retailers: at least 67 % of the total shelf life must remain on delivery
            days = Math.max(days, (long) Math.ceil(p.getShelfLifeDays() * r.getMinShelfLifePercent() / 100.0));
        }
        return new Policy(r == null ? null : r.getId(), r == null ? null : r.getName(), rotation,
                r == null ? AllocationLocationOrder.PICK_FACE_FIRST : r.getLocationOrder(), LocalDate.now().plusDays(days),
                r == null ? null : r.getSourceZoneId(), r != null && Boolean.TRUE.equals(r.getSingleLot()));
    }

    /** Active rules of a warehouse in evaluation order (for the strategy screen). */
    public List<AllocationRule> list(Long warehouseId) {
        return rules.findAll(Specs.<AllocationRule>eq("warehouseId", warehouseId), Sort.by("seq", "id"));
    }
}
