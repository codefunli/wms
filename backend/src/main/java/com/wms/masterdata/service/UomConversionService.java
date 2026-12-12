package com.wms.masterdata.service;

import com.wms.common.data.Specs;
import com.wms.common.error.ApiException;
import com.wms.common.error.ErrorCode;
import com.wms.common.i18n.Messages;
import com.wms.common.label.Gs1;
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

    /** A scan: the product and unit, plus lot / expiry / count when the barcode was a GS1-128 label. */
    public record ScanMatch(Scanned scanned, Gs1.Parsed gs1) {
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

    /**
     * Resolves what a scanner sent. GS1-128 labels (supplier pallet / carton labels and our own receiving labels)
     * are parsed: the product comes from AI 01/02 (GTIN, matched with or without leading zeros) or AI 240 (SKU),
     * and lot, expiry and count are returned so the PDA does not have to ask for them.
     */
    public ScanMatch resolveScan(String barcode) {
        Gs1.Parsed gs1 = Gs1.parse(barcode);
        if (gs1 == null) {
            return new ScanMatch(resolve(barcode), null);
        }
        if (gs1.gtin() != null) {
            String g = gs1.gtin();
            java.util.List<String> candidates = new java.util.ArrayList<>(java.util.List.of(g));
            String trimmed = g.replaceFirst("^0+", "");
            for (int len : new int[]{13, 12, 8}) {
                if (trimmed.length() <= len) {
                    candidates.add("0".repeat(len - trimmed.length()) + trimmed);
                }
            }
            for (String c : candidates) {
                try {
                    return new ScanMatch(resolve(c), gs1);
                } catch (ApiException e) {
                    // try the next form
                }
            }
            throw new ApiException(ErrorCode.BARCODE_NOT_FOUND, g);
        }
        if (gs1.productId() != null) {
            return new ScanMatch(resolve(gs1.productId()), gs1);
        }
        throw new ApiException(ErrorCode.BARCODE_NOT_FOUND, barcode.trim());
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
