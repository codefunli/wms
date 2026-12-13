package com.wms.masterdata.service;

import static com.wms.common.data.Specs.eq;
import static com.wms.common.data.Specs.notId;
import static com.wms.common.data.Specs.trimToNull;

import com.wms.common.data.Specs;
import com.wms.common.error.ApiException;
import com.wms.common.error.ErrorCode;
import com.wms.masterdata.domain.Warehouse;
import com.wms.masterdata.domain.Zone;
import com.wms.masterdata.repository.WarehouseRepository;
import com.wms.masterdata.repository.ZoneRepository;
import com.wms.masterdata.web.WarehouseDtos.WarehouseRequest;
import com.wms.masterdata.web.WarehouseDtos.ZoneRequest;
import java.util.List;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class WarehouseService {

    private final WarehouseRepository warehouses;
    private final ZoneRepository zones;

    public WarehouseService(WarehouseRepository warehouses, ZoneRepository zones) {
        this.warehouses = warehouses;
        this.zones = zones;
    }

    @Transactional(readOnly = true)
    public List<Warehouse> list() {
        return warehouses.findAll(Sort.by("code"));
    }

    @Transactional(readOnly = true)
    public Warehouse get(Long id) {
        return warehouses.findById(id).orElseThrow(() -> ApiException.notFound("warehouse", id));
    }

    @Transactional
    public Warehouse save(Long id, WarehouseRequest req) {
        Warehouse w = id == null ? new Warehouse() : get(id);
        String code = req.code().trim();
        if (warehouses.exists(Specs.<Warehouse>eq("code", code).and(notId(w.getId())))) {
            throw new ApiException(ErrorCode.DUPLICATE_CODE, code);
        }
        w.setCode(code);
        w.setName(req.name().trim());
        w.setAddress(trimToNull(req.address()));
        w.setIsActive(req.isActive() == null || req.isActive());
        return warehouses.save(w);
    }

    @Transactional
    public void delete(Long id) {
        warehouses.delete(get(id));
        warehouses.flush();
    }

    @Transactional(readOnly = true)
    public List<Zone> zones(Long warehouseId) {
        get(warehouseId);
        return zones.findAll(Specs.<Zone>eq("warehouseId", warehouseId), Sort.by("code"));
    }

    @Transactional(readOnly = true)
    public Zone zone(Long warehouseId, Long zoneId) {
        return zones.findById(zoneId).filter(z -> z.getWarehouseId().equals(warehouseId))
                .orElseThrow(() -> ApiException.notFound("zone", zoneId));
    }

    @Transactional
    public Zone saveZone(Long warehouseId, Long zoneId, ZoneRequest req) {
        get(warehouseId);
        Zone z = zoneId == null ? new Zone() : zone(warehouseId, zoneId);
        String code = req.code().trim();
        if (zones.exists(Specs.<Zone>eq("warehouseId", warehouseId).and(eq("code", code)).and(notId(z.getId())))) {
            throw new ApiException(ErrorCode.DUPLICATE_CODE, code);
        }
        z.setWarehouseId(warehouseId);
        z.setCode(code);
        z.setName(trimToNull(req.name()));
        z.setZoneType(req.zoneType());
        return zones.save(z);
    }

    @Transactional
    public void deleteZone(Long warehouseId, Long zoneId) {
        zones.delete(zone(warehouseId, zoneId));
        zones.flush();
    }
}
