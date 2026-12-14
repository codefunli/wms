package com.wms.masterdata.web;

import com.wms.masterdata.service.UomConversionService;
import java.math.BigDecimal;
import java.time.LocalDate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** What a scanned code is: lets the PDA show the product (and GS1 lot / expiry / count) before recording. */
@RestController
public class BarcodeController {

    public record Resolved(Long productId, String sku, String name, Long uomId, String uomCode, String baseUomCode,
                           BigDecimal factor, boolean trackLot,
                           boolean trackExpiry, boolean requiresQc, boolean gs1, String lotNo, LocalDate expiryDate,
                           LocalDate productionDate, Integer count, boolean trackSerial, String serial,
                           Long ownerId, String ownerCode) {
    }

    private final UomConversionService conversion;
    private final com.wms.masterdata.service.OwnerService owners;
    private final com.wms.masterdata.repository.UomRepository uoms;

    public BarcodeController(UomConversionService conversion, com.wms.masterdata.repository.UomRepository uoms,
                             com.wms.masterdata.service.OwnerService owners) {
        this.owners = owners;
        this.conversion = conversion;
        this.uoms = uoms;
    }

    @GetMapping("/api/v1/barcodes/resolve")
    public Resolved resolve(@RequestParam String code, @RequestParam(required = false) Long ownerId) {
        var m = conversion.resolveScan(code, p -> p.getOwnerId().equals(ownerId));
        var p = m.scanned().product();
        var g = m.gs1();
        return new Resolved(p.getId(), p.getSku(), p.getName(), m.scanned().uomId(), code(m.scanned().uomId()),
                code(p.getBaseUomId()), m.scanned().factor(),
                Boolean.TRUE.equals(p.getTrackLot()), Boolean.TRUE.equals(p.getTrackExpiry()),
                Boolean.TRUE.equals(p.getRequiresQc()), g != null, g == null ? null : g.lot(),
                g == null ? null : g.expiry(), g == null ? null : g.productionDate(), g == null ? null : g.count(),
                Boolean.TRUE.equals(p.getTrackSerial()), g == null ? null : g.serial(), p.getOwnerId(), owners.code(p.getOwnerId()));
    }

    private String code(Long uomId) {
        return uoms.findById(uomId).map(u -> u.getCode()).orElse(null);
    }
}
