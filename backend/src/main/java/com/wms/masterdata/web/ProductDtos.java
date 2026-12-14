package com.wms.masterdata.web;

import com.wms.masterdata.domain.Product;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;

/** Request and response bodies of /api/v1/products. */
public final class ProductDtos {

    private ProductDtos() {
    }

    /** ownerId may be left out when the warehouse has a single owner; it cannot change once the product exists. */
    public record ProductRequest(
            Long ownerId,
            @NotBlank @Size(max = 64) String sku,
            @NotBlank @Size(max = 255) String name,
            Long categoryId,
            @NotNull Long baseUomId,
            @Size(max = 64) String barcode,
            boolean trackLot,
            boolean trackExpiry,
            boolean trackSerial,
            boolean requiresQc,
            @PositiveOrZero Integer shelfLifeDays,
            @DecimalMin("0") BigDecimal lengthCm,
            @DecimalMin("0") BigDecimal widthCm,
            @DecimalMin("0") BigDecimal heightCm,
            @DecimalMin("0") BigDecimal weightKg,
            @DecimalMin("0") BigDecimal minStock,
            @DecimalMin("0") BigDecimal maxStock,
            @Size(max = 500) String imageUrl,
            Boolean isActive) {
    }

    public record ProductResponse(Long id, Long ownerId, String sku, String name, Long categoryId, Long baseUomId, String barcode,
                                  boolean trackLot, boolean trackExpiry, boolean trackSerial, boolean requiresQc,
                                  Integer shelfLifeDays, BigDecimal lengthCm, BigDecimal widthCm, BigDecimal heightCm,
                                  BigDecimal weightKg, BigDecimal minStock, BigDecimal maxStock, String imageUrl,
                                  boolean isActive) {

        public static ProductResponse of(Product p) {
            return new ProductResponse(p.getId(), p.getOwnerId(), p.getSku(), p.getName(), p.getCategoryId(), p.getBaseUomId(),
                    p.getBarcode(), p.getTrackLot(), p.getTrackExpiry(), p.getTrackSerial(), p.getRequiresQc(),
                    p.getShelfLifeDays(), p.getLengthCm(), p.getWidthCm(), p.getHeightCm(), p.getWeightKg(),
                    p.getMinStock(), p.getMaxStock(), p.getImageUrl(), p.getIsActive());
        }
    }
}
