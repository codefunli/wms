package com.wms.masterdata.service;

import static com.wms.common.data.Specs.eq;
import static com.wms.common.data.Specs.notId;
import static com.wms.common.data.Specs.trimToNull;

import com.wms.auth.service.CurrentUser;
import com.wms.common.data.Specs;
import com.wms.common.error.ApiException;
import com.wms.common.error.ErrorCode;
import com.wms.masterdata.domain.Location;
import com.wms.masterdata.domain.LocationStatus;
import com.wms.masterdata.domain.LocationType;
import com.wms.masterdata.repository.LocationRepository;
import com.wms.masterdata.web.LocationDtos.BulkRequest;
import com.wms.masterdata.web.LocationDtos.BulkResponse;
import com.wms.masterdata.web.LocationDtos.LocationRequest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class LocationService {

    /** Upper bound for one bulk request, to keep a typo (A-Z x 99 x 99 x 99) from creating millions of rows. */
    public static final int BULK_LIMIT = 5000;

    private final LocationRepository locations;
    private final WarehouseService warehouses;

    public LocationService(LocationRepository locations, WarehouseService warehouses) {
        this.locations = locations;
        this.warehouses = warehouses;
    }

    @Transactional(readOnly = true)
    public Page<Location> search(Long warehouseId, Long zoneId, LocationStatus status, String q, Pageable pageable) {
        return locations.findAll(Specs.<Location>eq("warehouseId", warehouseId).and(eq("zoneId", zoneId)).and(eq("status", status))
                .and(Specs.search(q, "code")), pageable);
    }


    @Transactional(readOnly = true)
    public Location get(Long id) {
        return locations.findById(id).orElseThrow(() -> ApiException.notFound("location", id));
    }

    /** Scan lookup used by the PDA: exact code within one warehouse. */
    @Transactional(readOnly = true)
    public Location lookup(Long warehouseId, String code) {
        CurrentUser.requireWarehouse(warehouseId);
        String c = code == null ? "" : code.trim().toUpperCase();
        return locations.findOne(Specs.<Location>eq("warehouseId", warehouseId).and(eq("code", c)))
                .orElseThrow(() -> new ApiException(ErrorCode.BARCODE_NOT_FOUND, c));
    }

    @Transactional
    public Location save(Long id, LocationRequest req) {
        Location l = id == null ? new Location() : get(id);
        checkZone(req.warehouseId(), req.zoneId());
        String code = req.code().trim();
        if (locations.exists(Specs.<Location>eq("warehouseId", req.warehouseId()).and(eq("code", code)).and(notId(l.getId())))) {
            throw new ApiException(ErrorCode.DUPLICATE_CODE, code);
        }
        l.setWarehouseId(req.warehouseId());
        l.setZoneId(req.zoneId());
        l.setCode(code);
        l.setAisle(trimToNull(req.aisle()));
        l.setRack(trimToNull(req.rack()));
        l.setLevel(trimToNull(req.level()));
        l.setBin(trimToNull(req.bin()));
        l.setLocationType(req.locationType() == null ? LocationType.BIN : req.locationType());
        l.setMaxWeightKg(req.maxWeightKg());
        l.setMaxVolumeM3(req.maxVolumeM3());
        l.setPickSequence(req.pickSequence());
        if (l.getStatus() == null) {
            l.setStatus(LocationStatus.AVAILABLE);
        }
        return locations.save(l);
    }

    @Transactional
    public BulkResponse bulk(BulkRequest req) {
        checkZone(req.warehouseId(), req.zoneId());
        char a1 = (char) Math.min(req.aisleFrom().charAt(0), req.aisleTo().charAt(0));
        char a2 = (char) Math.max(req.aisleFrom().charAt(0), req.aisleTo().charAt(0));
        int[] racks = range(req.rackFrom(), req.rackTo());
        int[] levels = range(req.levelFrom(), req.levelTo());
        int[] bins = range(req.binFrom(), req.binTo());
        long total = (long) (a2 - a1 + 1) * racks.length * levels.length * bins.length;
        if (total > BULK_LIMIT) {
            throw new ApiException(ErrorCode.BULK_LIMIT_EXCEEDED, total, BULK_LIMIT);
        }
        Set<String> existing = new HashSet<>();
        locations.findAll(Specs.<Location>eq("warehouseId", req.warehouseId())).forEach(l -> existing.add(l.getCode()));
        // Pick sequence continues after the highest one in the warehouse, in generation order (aisle, rack, level, bin)
        int seq = locations.findAll(Specs.<Location>eq("warehouseId", req.warehouseId())).stream()
                .map(Location::getPickSequence).filter(java.util.Objects::nonNull).max(Integer::compare).orElse(0);
        List<Location> batch = new ArrayList<>();
        int skipped = 0;
        for (char a = a1; a <= a2; a++) {
            for (int r : racks) {
                for (int lv : levels) {
                    for (int b : bins) {
                        String code = "%c-%02d-%02d-%02d".formatted(a, r, lv, b);
                        if (!existing.add(code)) {
                            skipped++;
                            continue;
                        }
                        Location l = new Location();
                        l.setWarehouseId(req.warehouseId());
                        l.setZoneId(req.zoneId());
                        l.setCode(code);
                        l.setAisle(String.valueOf(a));
                        l.setRack("%02d".formatted(r));
                        l.setLevel("%02d".formatted(lv));
                        l.setBin("%02d".formatted(b));
                        l.setLocationType(req.locationType() == null ? LocationType.BIN : req.locationType());
                        l.setPickSequence(++seq);
                        l.setStatus(LocationStatus.AVAILABLE);
                        batch.add(l);
                    }
                }
            }
        }
        locations.saveAll(batch);
        return new BulkResponse(batch.size(), skipped);
    }

    @Transactional
    public Location setStatus(Long id, LocationStatus status) {
        Location l = get(id);
        l.setStatus(status);
        return l;
    }

    @Transactional
    public void delete(Long id) {
        locations.delete(get(id));
        locations.flush();
    }

    /** The zone must exist inside the given warehouse (404 otherwise). */
    private void checkZone(Long warehouseId, Long zoneId) {
        warehouses.zone(warehouseId, zoneId);
    }

    private static int[] range(int from, int to) {
        return java.util.stream.IntStream.rangeClosed(Math.min(from, to), Math.max(from, to)).toArray();
    }
}
