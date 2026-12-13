package com.wms.outbound.service;

import com.wms.auth.service.CurrentUser;
import com.wms.common.data.Specs;
import com.wms.common.error.ApiException;
import com.wms.common.error.ErrorCode;
import com.wms.common.i18n.Messages;
import com.wms.common.web.Versions;
import com.wms.masterdata.domain.Partner;
import com.wms.masterdata.domain.PartnerType;
import com.wms.masterdata.domain.Zone;
import com.wms.masterdata.domain.ZoneType;
import com.wms.masterdata.repository.CategoryRepository;
import com.wms.masterdata.repository.PartnerRepository;
import com.wms.masterdata.repository.ProductRepository;
import com.wms.masterdata.repository.ZoneRepository;
import com.wms.outbound.domain.AllocationLocationOrder;
import com.wms.outbound.domain.AllocationRule;
import com.wms.outbound.repository.AllocationRuleRepository;
import com.wms.outbound.web.OutboundDtos.AllocationRuleRequest;
import com.wms.outbound.web.OutboundDtos.AllocationRuleView;
import java.util.List;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Maintenance of allocation rules (design doc 8.5). */
@Service
@Transactional
public class AllocationStrategyService {

    private final AllocationRuleRepository rules;
    private final ProductRepository products;
    private final CategoryRepository categories;
    private final PartnerRepository partners;
    private final ZoneRepository zones;
    private final Messages messages;

    public AllocationStrategyService(AllocationRuleRepository rules, ProductRepository products, CategoryRepository categories,
                                     PartnerRepository partners, ZoneRepository zones, Messages messages) {
        this.rules = rules;
        this.products = products;
        this.categories = categories;
        this.partners = partners;
        this.zones = zones;
        this.messages = messages;
    }

    @Transactional(readOnly = true)
    public List<AllocationRuleView> list(Long warehouseId) {
        CurrentUser.requireWarehouse(warehouseId);
        return rules.findAll(Specs.<AllocationRule>eq("warehouseId", warehouseId), Sort.by("seq", "id")).stream().map(this::view).toList();
    }

    public AllocationRuleView save(Long id, AllocationRuleRequest req) {
        AllocationRule r = id == null ? new AllocationRule() : get(id);
        if (id != null) {
            Versions.check(req.version(), r.getVersion());
            if (!r.getWarehouseId().equals(req.warehouseId())) {
                throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.ruleOtherWarehouse"));
            }
        }
        CurrentUser.requireWarehouse(req.warehouseId());
        if (req.productId() != null && !products.existsById(req.productId())) {
            throw ApiException.notFound("product", req.productId());
        }
        if (req.categoryId() != null && !categories.existsById(req.categoryId())) {
            throw ApiException.notFound("category", req.categoryId());
        }
        if (req.customerId() != null) {
            Partner c = partners.findById(req.customerId()).orElseThrow(() -> ApiException.notFound("partner", req.customerId()));
            if (c.getType() != PartnerType.CUSTOMER) {
                throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.notCustomer", c.getCode()));
            }
        }
        if (req.sourceZoneId() != null) {
            Zone z = zones.findById(req.sourceZoneId()).orElseThrow(() -> ApiException.notFound("zone", req.sourceZoneId()));
            if (!z.getWarehouseId().equals(req.warehouseId())) {
                throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.zoneOtherWarehouse", z.getCode(), req.warehouseId()));
            }
            if (z.getZoneType() != ZoneType.PICKING && z.getZoneType() != ZoneType.STORAGE) {
                throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.pickFaceZone", z.getCode()));
            }
        }
        r.setWarehouseId(req.warehouseId());
        r.setSeq(req.seq());
        r.setName(req.name().trim());
        r.setCustomerId(req.customerId());
        r.setProductId(req.productId());
        r.setCategoryId(req.categoryId());
        r.setOrderType(req.orderType());
        r.setRotation(req.rotation());
        r.setLocationOrder(req.locationOrder() == null ? AllocationLocationOrder.PICK_FACE_FIRST : req.locationOrder());
        r.setSourceZoneId(req.sourceZoneId());
        r.setMinShelfLifeDays(req.minShelfLifeDays());
        r.setMinShelfLifePercent(req.minShelfLifePercent());
        r.setSingleLot(Boolean.TRUE.equals(req.singleLot()));
        r.setIsActive(req.active() == null || req.active());
        return view(rules.saveAndFlush(r));
    }

    public void delete(Long id, Long version) {
        AllocationRule r = get(id);
        CurrentUser.requireWarehouse(r.getWarehouseId());
        Versions.check(version, r.getVersion());
        rules.delete(r);
    }

    private AllocationRule get(Long id) {
        return rules.findById(id).orElseThrow(() -> ApiException.notFound("allocationRule", id));
    }

    private AllocationRuleView view(AllocationRule r) {
        return new AllocationRuleView(r.getId(), r.getWarehouseId(), r.getSeq(), r.getName(), r.getCustomerId(),
                r.getCustomerId() == null ? null : partners.findById(r.getCustomerId()).map(Partner::getName).orElse(null),
                r.getProductId(), r.getProductId() == null ? null : products.findById(r.getProductId()).map(p -> p.getSku()).orElse(null),
                r.getCategoryId(), r.getCategoryId() == null ? null : categories.findById(r.getCategoryId()).map(c -> c.getName()).orElse(null),
                r.getOrderType(), r.getRotation(), r.getLocationOrder(), r.getSourceZoneId(),
                r.getSourceZoneId() == null ? null : zones.findById(r.getSourceZoneId()).map(Zone::getCode).orElse(null),
                r.getMinShelfLifeDays(), r.getMinShelfLifePercent(), r.getSingleLot(), r.getIsActive(), r.getVersion());
    }
}
