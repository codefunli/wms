package com.wms.masterdata.service;

import com.wms.common.error.ApiException;
import com.wms.common.error.ErrorCode;
import com.wms.masterdata.domain.Product;
import com.wms.masterdata.repository.CategoryRepository;
import com.wms.masterdata.repository.ProductRepository;
import com.wms.masterdata.repository.UomRepository;
import com.wms.masterdata.web.ProductDtos.ProductRequest;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Products (MD-01, MD-03); reference implementation of a master-data CRUD service. */
@Service
public class ProductService {

    private final ProductRepository products;
    private final UomRepository uoms;
    private final CategoryRepository categories;
    private final JdbcTemplate jdbc;

    public ProductService(ProductRepository products, UomRepository uoms, CategoryRepository categories, JdbcTemplate jdbc) {
        this.products = products;
        this.uoms = uoms;
        this.categories = categories;
        this.jdbc = jdbc;
    }

    /** A barcode identifies one product unit: it may be on no other product nor on any product's pack unit. */
    public boolean barcodeTaken(String barcode, Long productId) {
        Long n = jdbc.queryForObject("""
                select (select count(*) from products where barcode = ? and id is distinct from ?)
                     + (select count(*) from product_uoms where barcode = ? and product_id is distinct from ?)""",
                Long.class, barcode, productId, barcode, productId);
        return n != null && n > 0;
    }

    @Transactional(readOnly = true)
    public Page<Product> search(String q, Long categoryId, Boolean isActive, Boolean trackLot, Pageable pageable) {
        Specification<Product> spec = (root, query, cb) -> cb.conjunction();
        if (q != null && !q.isBlank()) {
            String like = "%" + q.trim().toLowerCase() + "%";
            spec = spec.and((root, query, cb) -> cb.or(
                    cb.like(cb.lower(root.get("sku")), like),
                    cb.like(cb.lower(root.get("name")), like),
                    cb.equal(root.get("barcode"), q.trim())));
        }
        if (categoryId != null) {
            spec = spec.and((root, query, cb) -> cb.equal(root.get("categoryId"), categoryId));
        }
        if (isActive != null) {
            spec = spec.and((root, query, cb) -> cb.equal(root.get("isActive"), isActive));
        }
        if (trackLot != null) {
            spec = spec.and((root, query, cb) -> cb.equal(root.get("trackLot"), trackLot));
        }
        return products.findAll(spec, pageable);
    }

    @Transactional(readOnly = true)
    public Product get(Long id) {
        return products.findById(id).orElseThrow(() -> ApiException.notFound("product", id));
    }

    @Transactional
    public Product create(ProductRequest req) {
        Product p = new Product();
        apply(p, req);
        return products.save(p);
    }

    @Transactional
    public Product update(Long id, ProductRequest req) {
        Product p = get(id);
        apply(p, req);
        return p;
    }

    private void apply(Product p, ProductRequest req) {
        if (!uoms.existsById(req.baseUomId())) {
            throw ApiException.notFound("uom", req.baseUomId());
        }
        if (req.categoryId() != null && !categories.existsById(req.categoryId())) {
            throw ApiException.notFound("category", req.categoryId());
        }
        if (req.minStock() != null && req.maxStock() != null && req.maxStock().compareTo(req.minStock()) < 0) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "maxStock");
        }
        products.findOne((root, query, cb) -> cb.equal(root.get("sku"), req.sku()))
                .filter(other -> !other.getId().equals(p.getId()))
                .ifPresent(other -> {
                    throw new ApiException(ErrorCode.DUPLICATE_CODE, req.sku());
                });
        String barcode = req.barcode() == null || req.barcode().isBlank() ? null : req.barcode().trim();
        if (barcode != null && barcodeTaken(barcode, p.getId())) {
            throw new ApiException(ErrorCode.DUPLICATE_CODE, barcode);
        }
        p.setSku(req.sku().trim());
        p.setName(req.name().trim());
        p.setCategoryId(req.categoryId());
        p.setBaseUomId(req.baseUomId());
        p.setBarcode(barcode);
        p.setTrackLot(req.trackLot());
        p.setTrackExpiry(req.trackExpiry());
        p.setTrackSerial(req.trackSerial());
        p.setRequiresQc(req.requiresQc());
        p.setShelfLifeDays(req.shelfLifeDays());
        p.setLengthCm(req.lengthCm());
        p.setWidthCm(req.widthCm());
        p.setHeightCm(req.heightCm());
        p.setWeightKg(req.weightKg());
        p.setImageUrl(req.imageUrl() == null || req.imageUrl().isBlank() ? null : req.imageUrl().trim());
        p.setMinStock(req.minStock());
        p.setMaxStock(req.maxStock());
        p.setIsActive(req.isActive() == null || req.isActive());
    }
}
