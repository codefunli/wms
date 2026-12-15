package com.wms.portal;

import com.wms.auth.service.CurrentUser;
import com.wms.common.i18n.Messages;
import com.wms.common.tx.TxRetry;
import com.wms.common.web.ActionRequest;
import com.wms.common.web.PageResponse;
import com.wms.inbound.domain.InboundOrderStatus;
import com.wms.inbound.web.InboundDtos;
import com.wms.outbound.domain.OutboundOrderStatus;
import com.wms.outbound.web.OutboundDtos;
import com.wms.portal.PortalDtos.InboundRequest;
import com.wms.portal.PortalDtos.LotRow;
import com.wms.portal.PortalDtos.OutboundRequest;
import com.wms.portal.PortalDtos.PartnerRef;
import com.wms.portal.PortalDtos.ProductRef;
import com.wms.portal.PortalDtos.ReportRef;
import com.wms.portal.PortalDtos.StockRow;
import com.wms.portal.PortalDtos.Summary;
import com.wms.report.ReportExporter;
import com.wms.report.ReportResult;
import com.wms.report.ReportService;
import jakarta.validation.Valid;
import java.net.URI;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Client portal API (design doc 8.33): reading needs PORTAL_VIEW, sending and cancelling orders PORTAL_ORDER. */
@RestController
@RequestMapping("/api/v1/portal")
public class PortalController {

    private static final MediaType XLSX = MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");

    private final PortalService portal;
    private final ReportService reports;
    private final ReportExporter exporter;
    private final Messages messages;
    private final JdbcTemplate jdbc;
    private final TxRetry tx;

    public PortalController(PortalService portal, ReportService reports, ReportExporter exporter, Messages messages,
                            JdbcTemplate jdbc, TxRetry tx) {
        this.portal = portal;
        this.reports = reports;
        this.exporter = exporter;
        this.messages = messages;
        this.jdbc = jdbc;
        this.tx = tx;
    }

    @GetMapping("/summary")
    @PreAuthorize("hasAuthority('PORTAL_VIEW')")
    public Summary summary(@RequestParam Long warehouseId) {
        return portal.summary(warehouseId);
    }

    @GetMapping("/stock")
    @PreAuthorize("hasAuthority('PORTAL_VIEW')")
    public PageResponse<StockRow> stock(@RequestParam Long warehouseId, @RequestParam(required = false) String q,
                                        @RequestParam(defaultValue = "false") boolean inStockOnly,
                                        @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        return portal.stock(warehouseId, q, inStockOnly, page, size);
    }

    @GetMapping("/stock/{productId}/lots")
    @PreAuthorize("hasAuthority('PORTAL_VIEW')")
    public List<LotRow> lots(@PathVariable Long productId, @RequestParam Long warehouseId) {
        return portal.lots(warehouseId, productId);
    }

    @GetMapping("/products")
    @PreAuthorize("hasAuthority('PORTAL_VIEW')")
    public List<ProductRef> products(@RequestParam(required = false) String q) {
        return portal.products(q);
    }

    @GetMapping("/partners")
    @PreAuthorize("hasAuthority('PORTAL_VIEW')")
    public List<PartnerRef> partners(@RequestParam String type) {
        return portal.partners(type);
    }

    // ---------- outbound orders

    @GetMapping("/outbound-orders")
    @PreAuthorize("hasAuthority('PORTAL_VIEW')")
    public PageResponse<OutboundDtos.OrderSummary> outboundOrders(
            @RequestParam Long warehouseId, @RequestParam(required = false) OutboundOrderStatus status,
            @RequestParam(required = false) String q,
            @PageableDefault(size = 20, sort = "id", direction = Sort.Direction.DESC) Pageable pageable) {
        return portal.outboundOrders(warehouseId, status, q, pageable);
    }

    @GetMapping("/outbound-orders/{id}")
    @PreAuthorize("hasAuthority('PORTAL_VIEW')")
    public OutboundDtos.OrderView outboundOrder(@PathVariable Long id) {
        return portal.outboundOrder(id);
    }

    @PostMapping("/outbound-orders")
    @PreAuthorize("hasAuthority('PORTAL_ORDER')")
    public ResponseEntity<OutboundDtos.OrderView> createOutbound(@Valid @RequestBody OutboundRequest body) {
        OutboundDtos.OrderView v = tx.run(() -> portal.createOutbound(body));
        return ResponseEntity.created(URI.create("/api/v1/portal/outbound-orders/" + v.id())).body(v);
    }

    @PostMapping("/outbound-orders/{id}/cancel")
    @PreAuthorize("hasAuthority('PORTAL_ORDER')")
    public OutboundDtos.OrderView cancelOutbound(@PathVariable Long id, @RequestBody(required = false) ActionRequest body) {
        return tx.run(() -> portal.cancelOutbound(id, body == null ? null : body.version()));
    }

    // ---------- inbound notices

    @GetMapping("/inbound-orders")
    @PreAuthorize("hasAuthority('PORTAL_VIEW')")
    public PageResponse<InboundDtos.OrderSummary> inboundOrders(
            @RequestParam Long warehouseId, @RequestParam(required = false) InboundOrderStatus status,
            @RequestParam(required = false) String q,
            @PageableDefault(size = 20, sort = "id", direction = Sort.Direction.DESC) Pageable pageable) {
        return portal.inboundOrders(warehouseId, status, q, pageable);
    }

    @GetMapping("/inbound-orders/{id}")
    @PreAuthorize("hasAuthority('PORTAL_VIEW')")
    public InboundDtos.OrderView inboundOrder(@PathVariable Long id) {
        return portal.inboundOrder(id);
    }

    @PostMapping("/inbound-orders")
    @PreAuthorize("hasAuthority('PORTAL_ORDER')")
    public ResponseEntity<InboundDtos.OrderView> createInbound(@Valid @RequestBody InboundRequest body) {
        InboundDtos.OrderView v = tx.run(() -> portal.createInbound(body));
        return ResponseEntity.created(URI.create("/api/v1/portal/inbound-orders/" + v.id())).body(v);
    }

    @PostMapping("/inbound-orders/{id}/cancel")
    @PreAuthorize("hasAuthority('PORTAL_ORDER')")
    public InboundDtos.OrderView cancelInbound(@PathVariable Long id, @RequestBody(required = false) ActionRequest body) {
        return tx.run(() -> portal.cancelInbound(id, body == null ? null : body.version()));
    }

    // ---------- reports

    @GetMapping("/reports")
    @PreAuthorize("hasAuthority('PORTAL_VIEW')")
    public List<ReportRef> reports() {
        PortalService.owner();
        return PortalService.REPORTS.stream()
                .map(c -> new ReportRef(c, messages.get("report." + c), messages.get("report." + c + ".description"))).toList();
    }

    /** format=json (default), xlsx or pdf: always limited to the client's own goods and orders. */
    @GetMapping("/reports/{code}")
    @PreAuthorize("hasAuthority('PORTAL_VIEW')")
    public ResponseEntity<?> report(@PathVariable String code, @RequestParam Long warehouseId,
                                    @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate fromDate,
                                    @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate toDate,
                                    @RequestParam(required = false) String groupBy,
                                    @RequestParam(required = false) Integer days,
                                    @RequestParam(defaultValue = "json") String format) {
        ReportResult r = reports.run(code, portal.reportParams(code, warehouseId, fromDate, toDate, groupBy, days));
        if (!"xlsx".equals(format) && !"pdf".equals(format)) {
            return ResponseEntity.ok(r);
        }
        List<String> names = jdbc.queryForList("select full_name from users where id = ?", String.class, CurrentUser.require().id());
        String by = names.isEmpty() ? CurrentUser.require().username() : names.get(0);
        String base = code + "-" + (toDate != null ? toDate : LocalDate.now(ReportService.BUSINESS_ZONE))
                .format(DateTimeFormatter.BASIC_ISO_DATE);
        boolean xlsx = "xlsx".equals(format);
        byte[] body = xlsx ? exporter.xlsx(r, by) : exporter.pdf(r, by);
        return ResponseEntity.ok().contentType(xlsx ? XLSX : MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(base + (xlsx ? ".xlsx" : ".pdf")).build().toString())
                .body(body);
    }
}
