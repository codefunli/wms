package com.wms.masterdata.web;

import com.wms.masterdata.domain.Warehouse;
import com.wms.masterdata.domain.Zone;
import com.wms.masterdata.domain.ZoneType;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** Request and response bodies of /api/v1/warehouses and /api/v1/warehouses/{id}/zones. */
public final class WarehouseDtos {

    private WarehouseDtos() {
    }

    /** Codes are printed on labels and scanned, so they are restricted to upper-case letters, digits, '-' and '_'. */
    public static final String CODE = "[A-Z0-9_-]+";

    public record WarehouseRequest(@NotBlank @Size(max = 20) @Pattern(regexp = CODE) String code,
                                   @NotBlank @Size(max = 150) String name,
                                   String address,
                                   Boolean isActive) {
    }

    public record WarehouseResponse(Long id, String code, String name, String address, boolean isActive) {
        public static WarehouseResponse of(Warehouse w) {
            return new WarehouseResponse(w.getId(), w.getCode(), w.getName(), w.getAddress(), w.getIsActive());
        }
    }

    public record ZoneRequest(@NotBlank @Size(max = 20) @Pattern(regexp = CODE) String code,
                              @Size(max = 100) String name,
                              @NotNull ZoneType zoneType) {
    }

    public record ZoneResponse(Long id, Long warehouseId, String code, String name, ZoneType zoneType) {
        public static ZoneResponse of(Zone z) {
            return new ZoneResponse(z.getId(), z.getWarehouseId(), z.getCode(), z.getName(), z.getZoneType());
        }
    }
}
