package com.wms.inventory.service;

import com.wms.common.data.Specs;
import com.wms.inventory.domain.AbcClass;
import com.wms.inventory.domain.PickFace;
import com.wms.inventory.domain.PutawayMethod;
import com.wms.inventory.domain.PutawayRule;
import com.wms.inventory.repository.PickFaceRepository;
import com.wms.inventory.repository.PutawayRuleRepository;
import com.wms.inventory.domain.StockStatus;
import com.wms.masterdata.domain.Location;
import com.wms.masterdata.domain.LocationStatus;
import com.wms.masterdata.domain.LocationType;
import com.wms.masterdata.domain.Product;
import com.wms.masterdata.domain.ZoneType;
import com.wms.masterdata.repository.ProductRepository;
import com.wms.masterdata.service.CategoryTree;
import com.wms.system.service.SettingsService;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Putaway strategy (design doc 8.4). Active putaway_rules of the warehouse are tried in seq order; every rule
 * whose conditions match the product (product, category tree, ABC class, stock status) contributes locations
 * found by its method, so later rules act as overflow when earlier ones have no room. With no matching rule the
 * built-in default applies: consolidate, then empty, ranked by ABC slotting along the pick path.
 */
@Service
@Transactional(readOnly = true)
public class PutawayService {

    /**
     * reasons: FIXED, SAME_LOT, SAME_PRODUCT, EMPTY, MIXED_PRODUCT, PICK_FACE_LOW, GOOD_FILL, SLOT_A / SLOT_B / SLOT_C,
     * NEAR. rule is the name of the putaway rule that found the location (null = built-in default).
     */
    public record Suggestion(Long locationId, String locationCode, ZoneType zoneType, int score, List<String> reasons,
                             Long ruleId, String rule) {
    }

    /** Stock already sitting at a location, with the per-unit dimensions needed for capacity math. */
    private record Content(Long locationId, Long productId, Long lotId, BigDecimal qty, BigDecimal unitWeight,
                           BigDecimal unitVolume) {
    }

    /** A location considered for putaway, with its position on the walk path (0 = first, 1 = last). */
    private record Slot(Location location, ZoneType zoneType, double pathPosition) {
    }

    /** Everything a rule needs about the goods being put away. */
    private record Goods(Long warehouseId, Product product, Long lotId, StockStatus status, BigDecimal qty, AbcClass abc,
                         boolean pickFaceShort) {
    }

    private static final BigDecimal CM3_PER_M3 = new BigDecimal("1000000");
    private static final BigDecimal FILL_TARGET = new BigDecimal("0.8");
    private static final BigDecimal HUNDRED = new BigDecimal("100");

    private final EntityManager em;
    private final ProductRepository products;
    private final SettingsService settings;
    private final AbcService abc;
    private final PutawayRuleRepository rules;
    private final PickFaceRepository pickFaces;
    private final CategoryTree categories;

    public PutawayService(EntityManager em, ProductRepository products, SettingsService settings, AbcService abc,
                          PutawayRuleRepository rules, PickFaceRepository pickFaces, CategoryTree categories) {
        this.em = em;
        this.products = products;
        this.settings = settings;
        this.abc = abc;
        this.rules = rules;
        this.pickFaces = pickFaces;
        this.categories = categories;
    }

    /** Zones that may hold stock of a given status. */
    public static Set<ZoneType> zonesFor(StockStatus status) {
        return switch (status) {
            case AVAILABLE -> Set.of(ZoneType.STORAGE, ZoneType.PICKING);
            case QUARANTINE, HOLD -> Set.of(ZoneType.QUARANTINE);
            case DAMAGED -> Set.of(ZoneType.DAMAGE);
        };
    }

    /** Active rules of the warehouse whose conditions match the goods, in evaluation order. */
    public List<PutawayRule> matchingRules(Long warehouseId, Long productId, StockStatus status) {
        Product product = products.findById(productId).orElseThrow();
        return matching(warehouseId, product, status, status == StockStatus.AVAILABLE ? abc.classOf(warehouseId, productId) : null);
    }

    private List<PutawayRule> matching(Long warehouseId, Product product, StockStatus status, AbcClass abcClass) {
        Set<Long> cats = categories.selfAndAncestors(product.getCategoryId());
        return rules.findAll(Specs.<PutawayRule>eq("warehouseId", warehouseId).and(Specs.eq("isActive", true)),
                        Sort.by("seq", "id")).stream()
                .filter(r -> r.getProductId() == null || r.getProductId().equals(product.getId()))
                .filter(r -> r.getCategoryId() == null || cats.contains(r.getCategoryId()))
                .filter(r -> r.getAbcClass() == null || r.getAbcClass() == abcClass)
                .filter(r -> r.getStockStatus() == null || r.getStockStatus() == status)
                .toList();
    }

    public List<Suggestion> suggest(Long warehouseId, Long productId, Long lotId, StockStatus status, BigDecimal qty, int limit) {
        Product product = products.findById(productId).orElseThrow();
        AbcClass abcClass = status == StockStatus.AVAILABLE ? abc.classOf(warehouseId, productId) : null;
        Goods g = new Goods(warehouseId, product, lotId, status, qty, abcClass,
                status == StockStatus.AVAILABLE && pickFaceBelowMin(warehouseId, product));
        Map<Long, List<Content>> contents = contents(warehouseId, null);
        List<Suggestion> out = new ArrayList<>();
        Set<Long> seen = new HashSet<>();
        List<PutawayRule> matched = matching(warehouseId, product, status, abcClass);
        if (matched.isEmpty()) {
            addAll(out, seen, byDefault(g, slots(warehouseId, zonesFor(status), null), contents), limit);
        }
        for (PutawayRule r : matched) {
            if (out.size() >= limit) {
                break;
            }
            addAll(out, seen, byRule(r, g, contents), limit);
        }
        // Rank across rules: earlier rules first, then the rule's own order
        List<Suggestion> ranked = new ArrayList<>();
        for (int i = 0; i < out.size(); i++) {
            Suggestion s = out.get(i);
            ranked.add(new Suggestion(s.locationId(), s.locationCode(), s.zoneType(), 1000 - i, s.reasons(), s.ruleId(), s.rule()));
        }
        return ranked;
    }

    private static void addAll(List<Suggestion> out, Set<Long> seen, List<Suggestion> found, int limit) {
        for (Suggestion s : found) {
            if (out.size() >= limit) {
                return;
            }
            if (seen.add(s.locationId())) {
                out.add(s);
            }
        }
    }

    /** Locations of the method's kind that pass the rule's mixing and fill limits, in the method's order. */
    private List<Suggestion> byRule(PutawayRule r, Goods g, Map<Long, List<Content>> contents) {
        Set<ZoneType> allowed = zonesFor(g.status());
        List<Slot> slots = slots(g.warehouseId(), allowed, r.getTargetZoneId());
        boolean mixedLots = r.getAllowMixedLots() != null ? r.getAllowMixedLots()
                : settings.flag(SettingsService.ALLOW_MIXED_LOTS, g.warehouseId(), true);
        boolean mixedProducts = r.getAllowMixedProducts() != null ? r.getAllowMixedProducts()
                : settings.flag(SettingsService.ALLOW_MIXED_PRODUCTS, g.warehouseId(), false);
        BigDecimal maxFill = r.getMaxFillPercent() == null ? BigDecimal.ONE
                : BigDecimal.valueOf(r.getMaxFillPercent()).divide(HUNDRED, 4, RoundingMode.HALF_UP);
        Map<Long, Integer> fixed = new HashMap<>();
        Map<Long, BigDecimal> fixedMax = new HashMap<>();
        if (r.getMethod() == PutawayMethod.FIXED_LOCATION) {
            for (PickFace f : pickFaces.findAll(Specs.<PickFace>eq("warehouseId", g.warehouseId())
                    .and(Specs.eq("productId", g.product().getId())), Sort.by("priority", "id"))) {
                fixed.put(f.getLocationId(), f.getPriority());
                if (f.getMaxQty() != null) {
                    fixedMax.put(f.getLocationId(), f.getMaxQty());
                }
            }
        }
        List<Suggestion> found = new ArrayList<>();
        Map<Long, Integer> order = new HashMap<>();
        for (Slot slot : slots) {
            Location l = slot.location();
            List<Content> here = contents.getOrDefault(l.getId(), List.of());
            Long productId = g.product().getId();
            boolean sameProduct = here.stream().anyMatch(c -> c.productId().equals(productId));
            boolean sameLot = here.stream().anyMatch(c -> c.productId().equals(productId) && Objects.equals(c.lotId(), g.lotId()));
            boolean otherProduct = here.stream().anyMatch(c -> !c.productId().equals(productId));
            boolean eligible = switch (r.getMethod()) {
                case FIXED_LOCATION -> fixed.containsKey(l.getId());
                case CONSOLIDATE -> sameProduct;
                case EMPTY_LOCATION -> here.isEmpty();
                case NEXT_AVAILABLE, ABC_SLOTTING -> true;
            };
            if (!eligible) {
                continue;
            }
            // Fixed locations are dedicated: mixing rules do not apply, the max quantity does
            if (r.getMethod() == PutawayMethod.FIXED_LOCATION) {
                BigDecimal max = fixedMax.get(l.getId());
                BigDecimal there = here.stream().filter(c -> c.productId().equals(productId)).map(Content::qty)
                        .reduce(BigDecimal.ZERO, BigDecimal::add);
                if (max != null && there.add(g.qty()).compareTo(max) > 0) {
                    continue;
                }
            } else if ((otherProduct && !mixedProducts) || (sameProduct && !sameLot && !mixedLots)) {
                continue;
            }
            if (!fits(l, here, g.product(), g.qty()) || fillRatio(l, here, g.product(), g.qty()).compareTo(maxFill) > 0) {
                continue;
            }
            List<String> reasons = new ArrayList<>();
            int score = switch (r.getMethod()) {
                case FIXED_LOCATION -> {
                    reasons.add("FIXED");
                    yield 1000 - fixed.get(l.getId());
                }
                case CONSOLIDATE -> {
                    reasons.add(sameLot ? "SAME_LOT" : "SAME_PRODUCT");
                    yield (sameLot ? 100 : 60) + (int) Math.round(10 * (1 - slot.pathPosition()));
                }
                case EMPTY_LOCATION -> {
                    reasons.add("EMPTY");
                    yield (int) Math.round(100 * (1 - slot.pathPosition()));
                }
                case NEXT_AVAILABLE -> {
                    reasons.add("NEAR");
                    yield (int) Math.round(100 * (1 - slot.pathPosition()));
                }
                case ABC_SLOTTING -> score(g, slot, here, sameLot, sameProduct, otherProduct, reasons);
            };
            if (r.getMethod() != PutawayMethod.ABC_SLOTTING && g.pickFaceShort() && slot.zoneType() == ZoneType.PICKING) {
                reasons.add("PICK_FACE_LOW");
                score += 30;
            }
            order.put(l.getId(), score);
            found.add(new Suggestion(l.getId(), l.getCode(), slot.zoneType(), score, reasons, r.getId(), r.getName()));
        }
        found.sort(Comparator.comparingInt((Suggestion s) -> order.get(s.locationId())).reversed());
        return found;
    }

    /** Built-in default when no rule matches: the scoring used before rules existed. */
    private List<Suggestion> byDefault(Goods g, List<Slot> slots, Map<Long, List<Content>> contents) {
        boolean mixedLots = settings.flag(SettingsService.ALLOW_MIXED_LOTS, g.warehouseId(), true);
        boolean mixedProducts = settings.flag(SettingsService.ALLOW_MIXED_PRODUCTS, g.warehouseId(), false);
        List<Suggestion> scored = new ArrayList<>();
        Long productId = g.product().getId();
        for (Slot slot : slots) {
            Location l = slot.location();
            List<Content> here = contents.getOrDefault(l.getId(), List.of());
            boolean sameProduct = here.stream().anyMatch(c -> c.productId().equals(productId));
            boolean sameLot = here.stream().anyMatch(c -> c.productId().equals(productId) && Objects.equals(c.lotId(), g.lotId()));
            boolean otherProduct = here.stream().anyMatch(c -> !c.productId().equals(productId));
            if ((otherProduct && !mixedProducts) || (sameProduct && !sameLot && !mixedLots) || !fits(l, here, g.product(), g.qty())) {
                continue;
            }
            List<String> reasons = new ArrayList<>();
            int score = score(g, slot, here, sameLot, sameProduct, otherProduct, reasons);
            scored.add(new Suggestion(l.getId(), l.getCode(), slot.zoneType(), score, reasons, null, null));
        }
        return scored.stream().sorted(Comparator.comparingInt(Suggestion::score).reversed()).toList();
    }

    /** Consolidation, emptiness, fill and ABC position on the walk path (A first, C last, B in the middle). */
    private int score(Goods g, Slot slot, List<Content> here, boolean sameLot, boolean sameProduct, boolean otherProduct,
                      List<String> reasons) {
        int score = 0;
        if (sameLot) {
            score += 100;
            reasons.add("SAME_LOT");
        } else if (sameProduct) {
            score += 60;
            reasons.add("SAME_PRODUCT");
        } else if (here.isEmpty()) {
            score += 40;
            reasons.add("EMPTY");
        }
        if (otherProduct) {
            score += 10;
            reasons.add("MIXED_PRODUCT");
        }
        if (g.pickFaceShort() && slot.zoneType() == ZoneType.PICKING) {
            score += 30;
            reasons.add("PICK_FACE_LOW");
        }
        if (fillRatio(slot.location(), here, g.product(), g.qty()).compareTo(FILL_TARGET) >= 0) {
            score += 10;
            reasons.add("GOOD_FILL");
        }
        double pos = slot.pathPosition();
        double fit = g.abc() == null ? 1 - pos : switch (g.abc()) {
            case A -> 1 - pos;
            case B -> 1 - Math.abs(2 * pos - 1);
            case C -> pos;
        };
        score += (int) Math.round(10 * fit);
        reasons.add(g.abc() == null ? "NEAR" : "SLOT_" + g.abc());
        return score;
    }

    /** Open storage locations of the allowed zone types (optionally one zone), in walk order. */
    private List<Slot> slots(Long warehouseId, Set<ZoneType> types, Long zoneId) {
        List<Object[]> rows = em.createQuery("""
                select l, z.zoneType from Location l join Zone z on z.id = l.zoneId
                where l.warehouseId = :wh and l.status = :open and l.locationType <> :dock and z.zoneType in :types
                  and (:zone is null or z.id = :zone)
                order by l.pickSequence nulls last, l.code
                """, Object[].class)
                .setParameter("wh", warehouseId).setParameter("open", LocationStatus.AVAILABLE)
                .setParameter("dock", LocationType.DOCK).setParameter("types", types).setParameter("zone", zoneId)
                .getResultList();
        if (settings.flag(SettingsService.COUNT_FREEZE_LOCATIONS, warehouseId, false)) {
            // Bins being counted take no new stock while frozen (design doc 8.10)
            @SuppressWarnings("unchecked")
            List<Number> frozen = em.createNativeQuery("""
                    select from_location_id from tasks where warehouse_id = ?1 and task_type = 'COUNT'
                      and status in ('PENDING', 'ASSIGNED', 'IN_PROGRESS')""").setParameter(1, warehouseId).getResultList();
            Set<Long> ids = new HashSet<>();
            frozen.forEach(x -> ids.add(x.longValue()));
            rows = rows.stream().filter(r -> !ids.contains(((Location) r[0]).getId())).toList();
        }
        int n = rows.size();
        List<Slot> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            out.add(new Slot((Location) rows.get(i)[0], (ZoneType) rows.get(i)[1], n <= 1 ? 0 : (double) i / (n - 1)));
        }
        return out;
    }

    /** Whether qty base units of the product still fit at the location (weight and volume). */
    public boolean fits(Location location, Long productId, BigDecimal qty) {
        Product product = products.findById(productId).orElseThrow();
        return fits(location, contents(location.getWarehouseId(), location.getId()).getOrDefault(location.getId(), List.of()),
                product, qty);
    }

    private boolean fits(Location l, List<Content> here, Product p, BigDecimal qty) {
        BigDecimal weight = sum(here, true).add(qty.multiply(unitWeight(p)));
        BigDecimal volume = sum(here, false).add(qty.multiply(unitVolume(p)));
        // A missing limit or missing product dimensions mean "no limit"
        return (l.getMaxWeightKg() == null || weight.compareTo(l.getMaxWeightKg()) <= 0)
                && (l.getMaxVolumeM3() == null || volume.compareTo(l.getMaxVolumeM3()) <= 0);
    }

    private BigDecimal fillRatio(Location l, List<Content> here, Product p, BigDecimal qty) {
        BigDecimal ratio = BigDecimal.ZERO;
        if (l.getMaxWeightKg() != null && l.getMaxWeightKg().signum() > 0) {
            ratio = ratio.max(sum(here, true).add(qty.multiply(unitWeight(p))).divide(l.getMaxWeightKg(), 4, RoundingMode.HALF_UP));
        }
        if (l.getMaxVolumeM3() != null && l.getMaxVolumeM3().signum() > 0) {
            ratio = ratio.max(sum(here, false).add(qty.multiply(unitVolume(p))).divide(l.getMaxVolumeM3(), 4, RoundingMode.HALF_UP));
        }
        return ratio;
    }

    private static BigDecimal sum(List<Content> here, boolean weight) {
        return here.stream().map(c -> c.qty().multiply(weight ? c.unitWeight() : c.unitVolume()))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static BigDecimal unitWeight(Product p) {
        return p.getWeightKg() == null ? BigDecimal.ZERO : p.getWeightKg();
    }

    private static BigDecimal unitVolume(Product p) {
        if (p.getLengthCm() == null || p.getWidthCm() == null || p.getHeightCm() == null) {
            return BigDecimal.ZERO;
        }
        return p.getLengthCm().multiply(p.getWidthCm()).multiply(p.getHeightCm()).divide(CM3_PER_M3, 10, RoundingMode.HALF_UP);
    }

    /** Non-empty stock per location of the warehouse (or of one location), all statuses. */
    private Map<Long, List<Content>> contents(Long warehouseId, Long locationId) {
        var query = em.createQuery("""
                select b.locationId, b.productId, b.lotId, sum(b.qtyOnHand), p
                from InventoryBalance b join Product p on p.id = b.productId
                where b.warehouseId = :wh and b.qtyOnHand > 0
                """ + (locationId == null ? "" : " and b.locationId = :loc")
                + " group by b.locationId, b.productId, b.lotId, p", Object[].class).setParameter("wh", warehouseId);
        if (locationId != null) {
            query.setParameter("loc", locationId);
        }
        List<Object[]> rows = query.getResultList();
        Map<Long, List<Content>> out = new HashMap<>();
        for (Object[] r : rows) {
            Product p = (Product) r[4];
            out.computeIfAbsent((Long) r[0], k -> new ArrayList<>())
                    .add(new Content((Long) r[0], (Long) r[1], (Long) r[2], (BigDecimal) r[3], unitWeight(p), unitVolume(p)));
        }
        return out;
    }

    private boolean pickFaceBelowMin(Long warehouseId, Product product) {
        if (product.getMinStock() == null) {
            return false;
        }
        BigDecimal available = em.createQuery("""
                select coalesce(sum(b.qtyOnHand - b.qtyReserved), 0)
                from InventoryBalance b join Location l on l.id = b.locationId join Zone z on z.id = l.zoneId
                where b.warehouseId = :wh and b.productId = :p and b.status = :avail and z.zoneType = :picking
                """, BigDecimal.class).setParameter("wh", warehouseId).setParameter("p", product.getId())
                .setParameter("avail", StockStatus.AVAILABLE).setParameter("picking", ZoneType.PICKING).getSingleResult();
        return available.compareTo(product.getMinStock()) < 0;
    }
}
