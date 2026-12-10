package com.wms.masterdata.service;

import com.wms.common.data.Specs;
import com.wms.common.error.ApiException;
import com.wms.common.error.ErrorCode;
import com.wms.common.i18n.Messages;
import com.wms.masterdata.domain.Product;
import com.wms.masterdata.domain.ProductUom;
import com.wms.masterdata.repository.ProductRepository;
import com.wms.masterdata.repository.ProductUomRepository;
import com.wms.masterdata.repository.UomRepository;
import java.math.BigDecimal;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Unit conversion and barcode resolution (design doc 8.2). Stock is always kept in the product's base unit. */
@Service
@Transactional(readOnly = true)
public class UomConversionService {

    /** What a scanned barcode means: this product, counted in this unit, which is factor base units. */
    public record Scanned(Product product, Long uomId, BigDecimal factor) {
    }

    private final ProductRepository products;
    private final ProductUomRepository productUoms;
    private final UomRepository uoms;
    private final Messages messages;

    public UomConversionService(ProductRepository products, ProductUomRepository productUoms, UomRepository uoms,
                                Messages messages) {
        this.products = products;
        this.productUoms = productUoms;
        this.uoms = uoms;
        this.messages = messages;
    }

    /** Base units in one unit of uomId for the product; the base unit itself is 1. */
    public BigDecimal factor(Product product, Long uomId) {
        if (uomId.equals(product.getBaseUomId())) {
            return BigDecimal.ONE;
        }
        return productUoms.findOne(Specs.<ProductUom>eq("productId", product.getId()).and(Specs.eq("uomId", uomId)))
                .map(ProductUom::getConversionFactor)
                .orElseThrow(() -> new ApiException(ErrorCode.INVALID_STATE, messages.get("state.uomNotDefined",
                        uoms.findById(uomId).map(u -> u.getCode()).orElse(String.valueOf(uomId)), product.getSku())));
    }

    /**
     * Converts a quantity to base units. The result may have at most 3 decimals; it is never rounded
     * (design doc 8.2), so 1/3 of a carton is refused instead of silently becoming 0.333.
     */
    public BigDecimal toBase(BigDecimal qty, BigDecimal factor) {
        BigDecimal base = qty.multiply(factor).stripTrailingZeros();
        if (base.signum() < 0 || base.scale() > 3) {
            throw new ApiException(ErrorCode.INVALID_QUANTITY, qty);
        }
        return base.setScale(Math.max(base.scale(), 0));
    }

    /** Product barcode (base unit) first, then unit barcodes, then the SKU itself. */
    public Scanned resolve(String barcode) {
        String code = barcode == null ? "" : barcode.trim();
        var byProduct = products.findOne(Specs.<Product>eq("barcode", code));
        if (byProduct.isPresent()) {
            return new Scanned(byProduct.get(), byProduct.get().getBaseUomId(), BigDecimal.ONE);
        }
        var byUnit = productUoms.findOne(Specs.<ProductUom>eq("barcode", code));
        if (byUnit.isPresent()) {
            ProductUom pu = byUnit.get();
            return new Scanned(products.findById(pu.getProductId()).orElseThrow(), pu.getUomId(), pu.getConversionFactor());
        }
        return products.findOne(Specs.<Product>eq("sku", code))
                .map(p -> new Scanned(p, p.getBaseUomId(), BigDecimal.ONE))
                .orElseThrow(() -> new ApiException(ErrorCode.BARCODE_NOT_FOUND, code));
    }
}
