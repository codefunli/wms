package com.wms.masterdata.service;

import static com.wms.common.data.Specs.eq;
import static com.wms.common.data.Specs.notId;
import static com.wms.common.data.Specs.search;
import static com.wms.common.data.Specs.trimToNull;

import com.wms.common.data.Specs;
import com.wms.common.error.ApiException;
import com.wms.common.error.ErrorCode;
import com.wms.common.i18n.Messages;
import com.wms.masterdata.domain.Category;
import com.wms.masterdata.domain.Partner;
import com.wms.masterdata.domain.PartnerType;
import com.wms.masterdata.domain.Product;
import com.wms.masterdata.domain.ProductUom;
import com.wms.masterdata.domain.Uom;
import com.wms.masterdata.repository.CategoryRepository;
import com.wms.masterdata.repository.PartnerRepository;
import com.wms.masterdata.repository.ProductRepository;
import com.wms.masterdata.repository.ProductUomRepository;
import com.wms.masterdata.repository.UomRepository;
import com.wms.masterdata.web.CatalogDtos.CategoryNode;
import com.wms.masterdata.web.CatalogDtos.CategoryRequest;
import com.wms.masterdata.web.CatalogDtos.PartnerRequest;
import com.wms.masterdata.web.CatalogDtos.ProductUomItem;
import com.wms.masterdata.web.CatalogDtos.UomRequest;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Partners, units of measure, categories and per-product unit conversions. */
@Service
public class CatalogService {

    private final PartnerRepository partners;
    private final UomRepository uoms;
    private final CategoryRepository categories;
    private final ProductRepository products;
    private final ProductUomRepository productUoms;
    private final Messages messages;
    private final OwnerService owners;

    public CatalogService(PartnerRepository partners, UomRepository uoms, CategoryRepository categories,
                          ProductRepository products, ProductUomRepository productUoms, Messages messages, OwnerService owners) {
        this.owners = owners;
        this.partners = partners;
        this.uoms = uoms;
        this.categories = categories;
        this.products = products;
        this.productUoms = productUoms;
        this.messages = messages;
    }

    // ---------- Partners

    @Transactional(readOnly = true)
    public Page<Partner> partners(Long ownerId, PartnerType type, String q, Boolean isActive, Pageable pageable) {
        // An owner's partners plus the shared ones (carriers)
        Specification<Partner> owned = ownerId == null ? null
                : (r, query, cb) -> cb.or(cb.equal(r.get("ownerId"), ownerId), cb.isNull(r.get("ownerId")));
        return partners.findAll(Specs.<Partner>eq("type", type).and(eq("isActive", isActive)).and(search(q, "code", "name")).and(owned), pageable);
    }

    @Transactional(readOnly = true)
    public Partner partner(Long id) {
        return partners.findById(id).orElseThrow(() -> ApiException.notFound("partner", id));
    }

    @Transactional
    public Partner savePartner(Long id, PartnerRequest req) {
        Partner p = id == null ? new Partner() : partner(id);
        String code = req.code().trim();
        // Suppliers and customers are an owner's own; carriers serve every owner
        Long ownerId = req.type() == PartnerType.CARRIER ? null
                : owners.resolve(req.ownerId() != null ? req.ownerId() : p.getOwnerId());
        Specification<Partner> sameOwner = (r, q, cb) -> ownerId == null ? cb.isNull(r.get("ownerId")) : cb.equal(r.get("ownerId"), ownerId);
        if (partners.exists(Specs.<Partner>eq("code", code).and(sameOwner).and(notId(p.getId())))) {
            throw new ApiException(ErrorCode.DUPLICATE_CODE, code);
        }
        p.setOwnerId(ownerId);
        p.setCode(code);
        p.setName(req.name().trim());
        p.setType(req.type());
        p.setTaxCode(trimToNull(req.taxCode()));
        p.setPhone(trimToNull(req.phone()));
        p.setEmail(trimToNull(req.email()));
        p.setAddress(trimToNull(req.address()));
        p.setIsActive(req.isActive() == null || req.isActive());
        return partners.save(p);
    }

    @Transactional
    public void deletePartner(Long id) {
        partners.delete(partner(id));
        partners.flush();
    }

    // ---------- Units of measure

    @Transactional(readOnly = true)
    public List<Uom> uoms() {
        return uoms.findAll(Sort.by("code"));
    }

    @Transactional(readOnly = true)
    public Uom uom(Long id) {
        return uoms.findById(id).orElseThrow(() -> ApiException.notFound("uom", id));
    }

    @Transactional
    public Uom saveUom(Long id, UomRequest req) {
        Uom u = id == null ? new Uom() : uom(id);
        String code = req.code().trim();
        if (uoms.exists(Specs.<Uom>eq("code", code).and(notId(u.getId())))) {
            throw new ApiException(ErrorCode.DUPLICATE_CODE, code);
        }
        u.setCode(code);
        u.setName(req.name().trim());
        return uoms.save(u);
    }

    @Transactional
    public void deleteUom(Long id) {
        uoms.delete(uom(id));
        uoms.flush();
    }

    // ---------- Categories

    @Transactional(readOnly = true)
    public List<Category> categories() {
        return categories.findAll(Sort.by("code"));
    }

    @Transactional(readOnly = true)
    public Category category(Long id) {
        return categories.findById(id).orElseThrow(() -> ApiException.notFound("category", id));
    }

    @Transactional(readOnly = true)
    public List<CategoryNode> categoryTree() {
        List<Category> all = categories();
        Map<Long, List<Category>> byParent = new HashMap<>();
        all.forEach(c -> byParent.computeIfAbsent(c.getParentId(), k -> new ArrayList<>()).add(c));
        return children(null, byParent);
    }

    private List<CategoryNode> children(Long parentId, Map<Long, List<Category>> byParent) {
        return byParent.getOrDefault(parentId, List.of()).stream()
                .map(c -> new CategoryNode(c.getId(), c.getCode(), c.getName(), children(c.getId(), byParent)))
                .toList();
    }

    @Transactional
    public Category saveCategory(Long id, CategoryRequest req) {
        Category c = id == null ? new Category() : category(id);
        String code = req.code().trim();
        if (categories.exists(Specs.<Category>eq("code", code).and(notId(c.getId())))) {
            throw new ApiException(ErrorCode.DUPLICATE_CODE, code);
        }
        if (req.parentId() != null) {
            // Walk up from the new parent; reaching this category means the change would create a cycle
            Set<Long> seen = new HashSet<>();
            for (Long p = req.parentId(); p != null; p = category(p).getParentId()) {
                if (p.equals(c.getId()) || !seen.add(p)) {
                    throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.categoryCycle"));
                }
            }
        }
        c.setCode(code);
        c.setName(req.name().trim());
        c.setParentId(req.parentId());
        return categories.save(c);
    }

    @Transactional
    public void deleteCategory(Long id) {
        categories.delete(category(id));
        categories.flush();
    }

    // ---------- Product units

    @Transactional(readOnly = true)
    public List<ProductUom> productUoms(Long productId) {
        product(productId);
        return productUoms.findAll(Specs.<ProductUom>eq("productId", productId), Sort.by("conversionFactor"));
    }

    /** Replaces the whole unit list of a product. The base unit, if listed, must have factor 1. */
    @Transactional
    public List<ProductUom> replaceProductUoms(Long productId, List<ProductUomItem> items) {
        Product product = product(productId);
        owners.lockBarcodes(product.getOwnerId());
        Set<Long> seenUoms = new HashSet<>();
        for (ProductUomItem item : items) {
            uom(item.uomId());
            if (!seenUoms.add(item.uomId())) {
                throw new ApiException(ErrorCode.DUPLICATE_CODE, uom(item.uomId()).getCode());
            }
            if (item.uomId().equals(product.getBaseUomId()) && item.conversionFactor().compareTo(BigDecimal.ONE) != 0) {
                throw new ApiException(ErrorCode.INVALID_STATE, messages.get("state.baseUomFactor"));
            }
            String barcode = trimToNull(item.barcode());
            if (barcode != null && owners.barcodeTaken(product.getOwnerId(), barcode, productId)) {
                throw new ApiException(ErrorCode.DUPLICATE_CODE, barcode);
            }
        }
        productUoms.deleteAll(productUoms.findAll(Specs.<ProductUom>eq("productId", productId)));
        productUoms.flush();
        List<ProductUom> saved = new ArrayList<>();
        for (ProductUomItem item : items) {
            ProductUom pu = new ProductUom();
            pu.setProductId(productId);
            pu.setUomId(item.uomId());
            pu.setConversionFactor(item.conversionFactor());
            pu.setBarcode(trimToNull(item.barcode()));
            saved.add(productUoms.save(pu));
        }
        return saved;
    }

    private Product product(Long id) {
        return products.findById(id).orElseThrow(() -> ApiException.notFound("product", id));
    }
}
