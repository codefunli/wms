package com.wms.masterdata.web;

import com.wms.masterdata.service.MasterImportService;
import com.wms.masterdata.service.MasterImportService.ImportResult;
import java.io.IOException;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** Excel import of products and locations (MD-07). dryRun=true only checks the file. */
@RestController
public class MasterImportController {

    private static final MediaType XLSX = MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");

    private final MasterImportService imports;

    public MasterImportController(MasterImportService imports) {
        this.imports = imports;
    }

    @GetMapping("/api/v1/products/import/template")
    @PreAuthorize("hasAuthority('MASTER_VIEW')")
    public ResponseEntity<byte[]> productTemplate() {
        return xlsx("products-template.xlsx", imports.productTemplate());
    }

    @PostMapping(value = "/api/v1/products/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAuthority('MASTER_EDIT')")
    public ImportResult importProducts(@RequestPart("file") MultipartFile file,
                                       @RequestParam(defaultValue = "false") boolean dryRun,
                                       @RequestParam(required = false) Long ownerId) throws IOException {
        return imports.importProducts(ownerId, file.getInputStream(), dryRun);
    }

    @GetMapping("/api/v1/locations/import/template")
    @PreAuthorize("hasAuthority('MASTER_VIEW')")
    public ResponseEntity<byte[]> locationTemplate() {
        return xlsx("locations-template.xlsx", imports.locationTemplate());
    }

    @PostMapping(value = "/api/v1/locations/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAuthority('WAREHOUSE_MANAGE')")
    public ImportResult importLocations(@RequestParam Long warehouseId, @RequestPart("file") MultipartFile file,
                                        @RequestParam(defaultValue = "false") boolean dryRun) throws IOException {
        return imports.importLocations(warehouseId, file.getInputStream(), dryRun);
    }

    private static ResponseEntity<byte[]> xlsx(String name, byte[] body) {
        return ResponseEntity.ok()
                .contentType(XLSX)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(name).build().toString())
                .body(body);
    }
}
