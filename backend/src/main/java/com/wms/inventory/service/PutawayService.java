package com.wms.inventory.service;

import com.wms.inventory.domain.AbcClass;
import com.wms.inventory.domain.StockStatus;
import com.wms.masterdata.domain.Location;
import com.wms.masterdata.domain.LocationStatus;
import com.wms.masterdata.domain.LocationType;
import com.wms.masterdata.domain.Product;
import com.wms.masterdata.domain.ZoneType;
import com.wms.masterdata.repository.ProductRepository;
import com.wms.system.service.SettingsService;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Putaway location suggestions and capacity checks (design doc 8.4). Walk-path scoring follows the product's ABC
 * class (slotting): A items go to the first locations of the pick path, C items to the last, B to the middle.
 */
@Service
@Transactional(readOnly = true)
public class PutawayService {

    /** reasons: SAME_LOT, SAME_PRODUCT, EMPTY, MIXED_PRODUCT, PICK_FACE_LOW, GOOD_FILL, SLOT_A / SLOT_B / SLOT_C / NEAR. */
    public record Suggestion(Long locationId, String locationCode, ZoneType zoneType, int score, List<String> reasons) {
    }

    /** Stock already sitting at a location, with the per-unit dimensions needed for capacity math. */
    private record Content(Long locationId, Long productId, Long lotId, BigDecimal qty, BigDecimal unitWeight,
                           BigDecimal unitVolume) {
    }

    private static final BigDecimal CM3_PER_M3 = new BigDecimal("1000000");
    private static final BigDecimal FILL_TARGET = new BigDecimal("0.8");

    private final EntityManager em;
    private final ProductRepository products;
    private final SettingsService settings;
    private final AbcService abc;

    public PutawayService(EntityManager em, ProductRepository products, SettingsService settings, AbcService abc) {
        this.em = em;
        this.products = products;
        this.settings = settings;
        this.abc = abc;
    }

    /** Zones that may hold stock of a given status. */
    public static Set<ZoneType> zonesFor(StockStatus status) {
        return switch (status) {
            case AVAILABLE -> Set.of(ZoneType.STORAGE, ZoneType.PICKING);
            case QUARANTINE, HOLD -> Set.of(ZoneType.QUARANTINE);
            case DAMAGED -> Set.of(ZoneType.DAMAGE);
        };
    }

    public List<Suggestion> suggest(Long warehouseId, Long productId, Long lotId, StockStatus status, BigDecimal qty, int limit) {
        Product product = products.findById(productId).orElseThrow();
        boolean mixedLots = settings.flag(SettingsService.ALLOW_MIXED_LOTS, warehouseId, true);
        boolean mixedProducts = settings.flag(SettingsService.ALLOW_MIXED_PRODUCTS, warehouseId, false);

        List<Object[]> rows = em.createQuery("""
                select l, z.zoneType from Location l join Zone z on z.id = l.zoneId
                where l.warehouseId = :wh and l.status = :open and l.locationType <> :dock and z.zoneType in :types
                order by l.pickSequence nulls last, l.code
                """, Object[].class)
                .setParameter("wh", warehouseId).setParameter("open", LocationStatus.AVAILABLE)
                .setParameter("dock", LocationType.DOCK).setParameter("types", zonesFor(status))
                .getResultList();
        Map<Long, List<Content>> contents = contents(warehouseId, null);
        boolean pickFaceShort = status == StockStatus.AVAILABLE && pickFaceBelowMin(warehouseId, product);
        AbcClass abcClass = status == StockStatus.AVAILABLE ? abc.classOf(warehouseId, productId) : null;

        List<Suggestion> scored = new ArrayList<>();
        int n = rows.size();
        for (int i = 0; i < n; i++) {
            Location l = (Location) rows.get(i)[0];
            ZoneType zoneType = (ZoneType) rows.get(i)[1];
            List<Content> here = contents.getOrDefault(l.getId(), List.of());
            boolean sameProduct = here.stream().anyMatch(c -> c.productId().equals(productId));
            boolean sameLot = here.stream().anyMatch(c -> c.productId().equals(productId) && Objects.equals(c.lotId(), lotId));
            boolean otherProduct = here.stream().anyMatch(c -> !c.productId().equals(productId));
            if ((otherProduct && !mixedProducts) || (sameProduct && !sameLot && !mixedLots)) {
                continue;
            }
            if (!fits(l, here, product, qty)) {
                continue;
            }
            int score = 0;
            List<String> reasons = new ArrayList<>();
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
            if (pickFaceShort && zoneType == ZoneType.PICKING) {
                score += 30;
                reasons.add("PICK_FACE_LOW");
            }
            if (fillRatio(l, here, product, qty).compareTo(FILL_TARGET) >= 0) {
                score += 10;
                reasons.add("GOOD_FILL");
            }
            // Position on the walk path: 0 = first location, 1 = last
            double pos = n <= 1 ? 0 : (double) i / (n - 1);
            double slot = abcClass == null ? 1 - pos : switch (abcClass) {
                case A -> 1 - pos;
                case B -> 1 - Math.abs(2 * pos - 1);
                case C -> pos;
            };
            score += (int) Math.round(10 * slot);
            reasons.add(abcClass == null ? "NEAR" : "SLOT_" + abcClass);
            scored.add(new Suggestion(l.getId(), l.getCode(), zoneType, score, reasons));
        }
        return scored.stream().sorted(Comparator.comparingInt(Suggestion::score).reversed()).limit(limit).toList();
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
