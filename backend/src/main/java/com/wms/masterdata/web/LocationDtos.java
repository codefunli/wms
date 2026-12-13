package com.wms.masterdata.web;

import com.wms.masterdata.domain.Location;
import com.wms.masterdata.domain.LocationStatus;
import com.wms.masterdata.domain.LocationType;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;

/** Request and response bodies of /api/v1/locations. */
public final class LocationDtos {

    private LocationDtos() {
    }

    public record LocationRequest(@NotNull Long warehouseId,
                                  @NotNull Long zoneId,
                                  @NotBlank @Size(max = 50) @Pattern(regexp = WarehouseDtos.CODE) String code,
                                  @Size(max = 10) String aisle,
                                  @Size(max = 10) String rack,
                                  @Size(max = 10) String level,
                                  @Size(max = 10) String bin,
                                  LocationType locationType,
                                  @DecimalMin("0") BigDecimal maxWeightKg,
                                  @DecimalMin("0") BigDecimal maxVolumeM3,
                                  @Min(0) Integer pickSequence) {
    }

    /**
     * Generates every combination aisle x rack x level x bin, e.g. aisles A-C, racks 1-10, levels 1-4, bins 1-5.
     * Codes look like A-01-02-03; racks, levels and bins are zero-padded to two digits.
     */
    public record BulkRequest(@NotNull Long warehouseId,
                              @NotNull Long zoneId,
                              @NotBlank @Pattern(regexp = "[A-Z]") String aisleFrom,
                              @NotBlank @Pattern(regexp = "[A-Z]") String aisleTo,
                              @NotNull @Min(1) @Max(99) Integer rackFrom,
                              @NotNull @Min(1) @Max(99) Integer rackTo,
                              @NotNull @Min(1) @Max(99) Integer levelFrom,
                              @NotNull @Min(1) @Max(99) Integer levelTo,
                              @NotNull @Min(1) @Max(99) Integer binFrom,
                              @NotNull @Min(1) @Max(99) Integer binTo,
                              LocationType locationType) {
    }

    public record BulkResponse(int created, int skipped) {
    }

    public record LocationResponse(Long id, Long warehouseId, Long zoneId, String code, String aisle, String rack,
                                   String level, String bin, LocationType locationType, BigDecimal maxWeightKg,
                                   BigDecimal maxVolumeM3, Integer pickSequence, LocationStatus status) {
        public static LocationResponse of(Location l) {
            return new LocationResponse(l.getId(), l.getWarehouseId(), l.getZoneId(), l.getCode(), l.getAisle(),
                    l.getRack(), l.getLevel(), l.getBin(), l.getLocationType(), l.getMaxWeightKg(),
                    l.getMaxVolumeM3(), l.getPickSequence(), l.getStatus());
        }
    }
}
