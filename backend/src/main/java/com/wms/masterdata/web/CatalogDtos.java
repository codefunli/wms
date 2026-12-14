package com.wms.masterdata.web;

import com.wms.masterdata.domain.Category;
import com.wms.masterdata.domain.Partner;
import com.wms.masterdata.domain.PartnerType;
import com.wms.masterdata.domain.ProductUom;
import com.wms.masterdata.domain.Uom;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.List;

/** Request and response bodies of the smaller master-data catalogs: partners, units, categories, product units. */
public final class CatalogDtos {

    private CatalogDtos() {
    }

    /** ownerId: the supplier's or customer's owner (may be left out with a single owner); carriers have none. */
    public record PartnerRequest(Long ownerId,
                                 @NotBlank @Size(max = 50) @Pattern(regexp = WarehouseDtos.CODE) String code,
                                 @NotBlank @Size(max = 255) String name,
                                 @NotNull PartnerType type,
                                 @Size(max = 20) String taxCode,
                                 @Size(max = 20) String phone,
                                 @Email @Size(max = 150) String email,
                                 String address,
                                 Boolean isActive) {
    }

    public record PartnerResponse(Long id, Long ownerId, String code, String name, PartnerType type, String taxCode, String phone,
                                  String email, String address, boolean isActive) {
        public static PartnerResponse of(Partner p) {
            return new PartnerResponse(p.getId(), p.getOwnerId(), p.getCode(), p.getName(), p.getType(), p.getTaxCode(), p.getPhone(),
                    p.getEmail(), p.getAddress(), p.getIsActive());
        }
    }

    public record UomRequest(@NotBlank @Size(max = 20) @Pattern(regexp = WarehouseDtos.CODE) String code,
                             @NotBlank @Size(max = 100) String name) {
    }

    public record UomResponse(Long id, String code, String name) {
        public static UomResponse of(Uom u) {
            return new UomResponse(u.getId(), u.getCode(), u.getName());
        }
    }

    public record CategoryRequest(@NotBlank @Size(max = 50) @Pattern(regexp = WarehouseDtos.CODE) String code,
                                  @NotBlank @Size(max = 150) String name,
                                  Long parentId) {
    }

    public record CategoryResponse(Long id, String code, String name, Long parentId) {
        public static CategoryResponse of(Category c) {
            return new CategoryResponse(c.getId(), c.getCode(), c.getName(), c.getParentId());
        }
    }

    public record CategoryNode(Long id, String code, String name, List<CategoryNode> children) {
    }

    public record ProductUomItem(@NotNull Long uomId,
                                 @NotNull @DecimalMin(value = "0", inclusive = false) BigDecimal conversionFactor,
                                 @Size(max = 64) String barcode) {
    }

    /** Full replacement of a product's unit list (PUT /products/{id}/uoms). */
    public record ProductUomsRequest(@NotNull @Valid List<ProductUomItem> items) {
    }

    public record ProductUomResponse(Long id, Long uomId, BigDecimal conversionFactor, String barcode) {
        public static ProductUomResponse of(ProductUom pu) {
            return new ProductUomResponse(pu.getId(), pu.getUomId(), pu.getConversionFactor(), pu.getBarcode());
        }
    }
}
