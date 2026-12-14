package com.wms.masterdata.web;

import com.wms.common.web.PageResponse;
import com.wms.masterdata.domain.PartnerType;
import com.wms.masterdata.service.CatalogService;
import com.wms.masterdata.web.CatalogDtos.CategoryNode;
import com.wms.masterdata.web.CatalogDtos.CategoryRequest;
import com.wms.masterdata.web.CatalogDtos.CategoryResponse;
import com.wms.masterdata.web.CatalogDtos.PartnerRequest;
import com.wms.masterdata.web.CatalogDtos.PartnerResponse;
import com.wms.masterdata.web.CatalogDtos.ProductUomResponse;
import com.wms.masterdata.web.CatalogDtos.ProductUomsRequest;
import com.wms.masterdata.web.CatalogDtos.UomRequest;
import com.wms.masterdata.web.CatalogDtos.UomResponse;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** /partners, /uoms, /categories and /products/{id}/uoms: read with MASTER_VIEW, write with MASTER_EDIT. */
@RestController
@RequestMapping("/api/v1")
public class CatalogController {

    private static final String VIEW = "hasAuthority('MASTER_VIEW')";
    private static final String EDIT = "hasAuthority('MASTER_EDIT')";

    private final CatalogService service;

    public CatalogController(CatalogService service) {
        this.service = service;
    }

    @GetMapping("/partners")
    @PreAuthorize(VIEW)
    public PageResponse<PartnerResponse> partners(@RequestParam(required = false) Long ownerId,
                                                  @RequestParam(required = false) PartnerType type,
                                                  @RequestParam(required = false) String q,
                                                  @RequestParam(required = false) Boolean isActive,
                                                  @PageableDefault(size = 20, sort = "code", direction = Sort.Direction.ASC) Pageable pageable) {
        return PageResponse.of(service.partners(ownerId, type, q, isActive, pageable), PartnerResponse::of);
    }

    @GetMapping("/partners/{id}")
    @PreAuthorize(VIEW)
    public PartnerResponse partner(@PathVariable Long id) {
        return PartnerResponse.of(service.partner(id));
    }

    @PostMapping("/partners")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize(EDIT)
    public PartnerResponse createPartner(@Valid @RequestBody PartnerRequest body) {
        return PartnerResponse.of(service.savePartner(null, body));
    }

    @PutMapping("/partners/{id}")
    @PreAuthorize(EDIT)
    public PartnerResponse updatePartner(@PathVariable Long id, @Valid @RequestBody PartnerRequest body) {
        return PartnerResponse.of(service.savePartner(id, body));
    }

    @DeleteMapping("/partners/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize(EDIT)
    public void deletePartner(@PathVariable Long id) {
        service.deletePartner(id);
    }

    @GetMapping("/uoms")
    @PreAuthorize(VIEW)
    public List<UomResponse> uoms() {
        return service.uoms().stream().map(UomResponse::of).toList();
    }

    @GetMapping("/uoms/{id}")
    @PreAuthorize(VIEW)
    public UomResponse uom(@PathVariable Long id) {
        return UomResponse.of(service.uom(id));
    }

    @PostMapping("/uoms")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize(EDIT)
    public UomResponse createUom(@Valid @RequestBody UomRequest body) {
        return UomResponse.of(service.saveUom(null, body));
    }

    @PutMapping("/uoms/{id}")
    @PreAuthorize(EDIT)
    public UomResponse updateUom(@PathVariable Long id, @Valid @RequestBody UomRequest body) {
        return UomResponse.of(service.saveUom(id, body));
    }

    @DeleteMapping("/uoms/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize(EDIT)
    public void deleteUom(@PathVariable Long id) {
        service.deleteUom(id);
    }

    @GetMapping("/categories")
    @PreAuthorize(VIEW)
    public List<CategoryResponse> categories() {
        return service.categories().stream().map(CategoryResponse::of).toList();
    }

    @GetMapping("/categories/tree")
    @PreAuthorize(VIEW)
    public List<CategoryNode> categoryTree() {
        return service.categoryTree();
    }

    @GetMapping("/categories/{id}")
    @PreAuthorize(VIEW)
    public CategoryResponse category(@PathVariable Long id) {
        return CategoryResponse.of(service.category(id));
    }

    @PostMapping("/categories")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize(EDIT)
    public CategoryResponse createCategory(@Valid @RequestBody CategoryRequest body) {
        return CategoryResponse.of(service.saveCategory(null, body));
    }

    @PutMapping("/categories/{id}")
    @PreAuthorize(EDIT)
    public CategoryResponse updateCategory(@PathVariable Long id, @Valid @RequestBody CategoryRequest body) {
        return CategoryResponse.of(service.saveCategory(id, body));
    }

    @DeleteMapping("/categories/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize(EDIT)
    public void deleteCategory(@PathVariable Long id) {
        service.deleteCategory(id);
    }

    @GetMapping("/products/{id}/uoms")
    @PreAuthorize(VIEW)
    public List<ProductUomResponse> productUoms(@PathVariable Long id) {
        return service.productUoms(id).stream().map(ProductUomResponse::of).toList();
    }

    @PutMapping("/products/{id}/uoms")
    @PreAuthorize(EDIT)
    public List<ProductUomResponse> replaceProductUoms(@PathVariable Long id, @Valid @RequestBody ProductUomsRequest body) {
        return service.replaceProductUoms(id, body.items()).stream().map(ProductUomResponse::of).toList();
    }
}
