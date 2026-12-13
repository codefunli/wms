package com.wms.inventory.service;

import com.wms.auth.service.CurrentUser;
import com.wms.common.data.Specs;
import com.wms.common.error.ApiException;
import com.wms.common.error.ErrorCode;
import com.wms.common.i18n.Messages;
import com.wms.common.web.Versions;
import com.wms.inventory.domain.PickFace;
import com.wms.inventory.domain.PutawayRule;
import com.wms.inventory.domain.StockStatus;
import com.wms.inventory.repository.PickFaceRepository;
import com.wms.inventory.repository.PutawayRuleRepository;
import com.wms.inventory.web.StrategyDtos.PickFaceRequest;
import com.wms.inventory.web.StrategyDtos.PickFaceView;
import com.wms.inventory.web.StrategyDtos.PutawayRuleRequest;
import com.wms.inventory.web.StrategyDtos.PutawayRuleView;
import com.wms.inventory.web.StrategyDtos.PutawaySimulation;
import com.wms.inventory.web.StrategyDtos.RuleRef;
import com.wms.masterdata.domain.Location;
import com.wms.masterdata.domain.Zone;
import com.wms.masterdata.domain.ZoneType;
import com.wms.masterdata.repository.CategoryRepository;
import com.wms.masterdata.repository.LocationRepository;
import com.wms.masterdata.repository.ProductRepository;
import com.wms.masterdata.repository.ZoneRepository;
import java.math.BigDecimal;
import java.util.List;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Maintenance of putaway rules and fixed pick locations, plus the "test a product" simulation (design doc 8.4). */
@Service
@Transactional
public class PutawayStrategyService {

    private final PutawayRuleRepository rules;
    private final PickFaceRepository faces;
    private final ProductRepository products;
    private final CategoryRepository categories;
    private final ZoneRepository zones;
    private final LocationRepository locations;
    private final PutawayService putaway;
    private final Messages messages;

    public PutawayStrategyService(PutawayRuleRepository rules, PickFaceRepository faces, ProductRepository products,
                                  CategoryRepository categories, ZoneRepository zones, LocationRepository locations,
                                  PutawayService putaway, Messages messages) {
        this.rules = rules;
        this.faces = faces;
        this.products = products;
        this.categories = categories;
        this.zones = zones;
        this.locations = locations;
        this.putaway = putaway;
        this.messages = messages;
    }

    // ---------- putaway rules

    @Transactional(readOnly = true)
    public List<PutawayRuleView> list(Long warehouseId) {
        CurrentUser.requireWarehouse(warehouseId);
        return rules.findAll(Specs.<PutawayRule>eq("warehouseId", warehouseId), Sort.by("seq", "id")).stream().map(this::view).toList();
    }

    public PutawayRuleView save(Long id, PutawayRuleRequest req) {
        PutawayRule r = id == null ? new PutawayRule() : get(id);
        if (id != null) {
            Versions.check(req.version(), r.getVersion());
        }
        CurrentUser.requireWarehouse(req.warehouseId());
        if (id != null && !r.getWarehouseId().equals(req.warehouseId())) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.ruleOtherWarehouse"));
        }
        checkRefs(req.warehouseId(), req.productId(), req.categoryId(), req.targetZoneId());
        if (req.targetZoneId() != null) {
            // A rule must not send goods of a status into a zone that cannot hold them (e.g. damaged into storage)
            Zone z = zones.findById(req.targetZoneId()).orElseThrow();
            if (req.stockStatus() != null && !PutawayService.zonesFor(req.stockStatus()).contains(z.getZoneType())) {
                throw new ApiException(ErrorCode.INVALID_STATE,
                        messages.get("state.zoneTypeForStatus", z.getCode(), z.getZoneType(), req.stockStatus()));
            }
        }
        r.setWarehouseId(req.warehouseId());
        r.setSeq(req.seq());
        r.setName(req.name().trim());
        r.setProductId(req.productId());
        r.setCategoryId(req.categoryId());
        r.setAbcClass(req.abcClass());
        r.setStockStatus(req.stockStatus());
        r.setTargetZoneId(req.targetZoneId());
        r.setMethod(req.method());
        r.setMaxFillPercent(req.maxFillPercent());
        r.setAllowMixedProducts(req.allowMixedProducts());
        r.setAllowMixedLots(req.allowMixedLots());
        r.setIsActive(req.active() == null || req.active());
        return view(rules.saveAndFlush(r));
    }

    public void delete(Long id, Long version) {
        PutawayRule r = get(id);
        CurrentUser.requireWarehouse(r.getWarehouseId());
        Versions.check(version, r.getVersion());
        rules.delete(r);
    }

    /** Which rules apply to the product and which locations the engine would suggest, in order. */
    @Transactional(readOnly = true)
    public PutawaySimulation simulate(Long warehouseId, Long productId, Long lotId, StockStatus status, BigDecimal qty) {
        CurrentUser.requireWarehouse(warehouseId);
        StockStatus st = status == null ? StockStatus.AVAILABLE : status;
        List<RuleRef> matched = putaway.matchingRules(warehouseId, productId, st).stream()
                .map(r -> new RuleRef(r.getId(), r.getSeq(), r.getName(), r.getMethod())).toList();
        return new PutawaySimulation(matched, putaway.suggest(warehouseId, productId, lotId, st, qty, 10));
    }

    private PutawayRule get(Long id) {
        return rules.findById(id).orElseThrow(() -> ApiException.notFound("putawayRule", id));
    }

    private PutawayRuleView view(PutawayRule r) {
        return new PutawayRuleView(r.getId(), r.getWarehouseId(), r.getSeq(), r.getName(), r.getProductId(),
                r.getProductId() == null ? null : products.findById(r.getProductId()).map(p -> p.getSku()).orElse(null),
                r.getCategoryId(),
                r.getCategoryId() == null ? null : categories.findById(r.getCategoryId()).map(c -> c.getName()).orElse(null),
                r.getAbcClass(), r.getStockStatus(), r.getTargetZoneId(),
                r.getTargetZoneId() == null ? null : zones.findById(r.getTargetZoneId()).map(Zone::getCode).orElse(null),
                r.getMethod(), r.getMaxFillPercent(), r.getAllowMixedProducts(), r.getAllowMixedLots(), r.getIsActive(),
                r.getVersion());
    }

    private void checkRefs(Long warehouseId, Long productId, Long categoryId, Long zoneId) {
        if (productId != null && !products.existsById(productId)) {
            throw ApiException.notFound("product", productId);
        }
        if (categoryId != null && !categories.existsById(categoryId)) {
            throw ApiException.notFound("category", categoryId);
        }
        if (zoneId != null) {
            Zone z = zones.findById(zoneId).orElseThrow(() -> ApiException.notFound("zone", zoneId));
            if (!z.getWarehouseId().equals(warehouseId)) {
                throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.zoneOtherWarehouse", z.getCode(), warehouseId));
            }
        }
    }

    // ---------- fixed pick locations

    @Transactional(readOnly = true)
    public List<PickFaceView> faces(Long warehouseId, Long productId) {
        CurrentUser.requireWarehouse(warehouseId);
        var spec = Specs.<PickFace>eq("warehouseId", warehouseId);
        if (productId != null) {
            spec = spec.and(Specs.eq("productId", productId));
        }
        return faces.findAll(spec, Sort.by("productId", "priority", "id")).stream().map(this::faceView).toList();
    }

    public PickFaceView saveFace(Long id, PickFaceRequest req) {
        PickFace f = id == null ? new PickFace() : faces.findById(id).orElseThrow(() -> ApiException.notFound("pickFace", id));
        CurrentUser.requireWarehouse(req.warehouseId());
        if (!products.existsById(req.productId())) {
            throw ApiException.notFound("product", req.productId());
        }
        Location l = locations.findById(req.locationId()).orElseThrow(() -> ApiException.notFound("location", req.locationId()));
        if (!l.getWarehouseId().equals(req.warehouseId())) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.locationOtherWarehouse", l.getCode(), req.warehouseId()));
        }
        ZoneType type = zones.findById(l.getZoneId()).map(Zone::getZoneType).orElse(null);
        if (type != ZoneType.PICKING && type != ZoneType.STORAGE) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.pickFaceZone", l.getCode()));
        }
        if (req.minQty() != null && req.maxQty() != null && req.minQty().compareTo(req.maxQty()) > 0) {
            throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.minAboveMax"));
        }
        f.setWarehouseId(req.warehouseId());
        f.setProductId(req.productId());
        f.setLocationId(req.locationId());
        f.setMinQty(req.minQty());
        f.setMaxQty(req.maxQty());
        f.setPriority(req.priority() == null ? 1 : req.priority());
        try {
            return faceView(faces.saveAndFlush(f));
        } catch (DataIntegrityViolationException e) {
            throw new ApiException(ErrorCode.DUPLICATE_CODE, l.getCode());
        }
    }

    public void deleteFace(Long id) {
        PickFace f = faces.findById(id).orElseThrow(() -> ApiException.notFound("pickFace", id));
        CurrentUser.requireWarehouse(f.getWarehouseId());
        faces.delete(f);
    }

    private PickFaceView faceView(PickFace f) {
        var p = products.findById(f.getProductId()).orElseThrow();
        var l = locations.findById(f.getLocationId()).orElseThrow();
        return new PickFaceView(f.getId(), f.getWarehouseId(), f.getProductId(), p.getSku(), p.getName(), f.getLocationId(),
                l.getCode(), f.getMinQty(), f.getMaxQty(), f.getPriority());
    }

}
