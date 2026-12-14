package com.wms.report;

import com.wms.auth.service.CurrentUser;
import com.wms.common.i18n.Messages;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Dashboard and reports (design doc 8.18, RPT-01 … RPT-05). */
@RestController
@PreAuthorize("hasAuthority('REPORT_VIEW')")
public class ReportController {

    private static final MediaType XLSX = MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");

    public record ReportInfo(String code, String title, String description) {
    }

    private final ReportService reports;
    private final ReportExporter exporter;
    private final DashboardService dashboard;
    private final Messages messages;
    private final JdbcTemplate jdbc;

    public ReportController(ReportService reports, ReportExporter exporter, DashboardService dashboard, Messages messages,
                            JdbcTemplate jdbc) {
        this.reports = reports;
        this.exporter = exporter;
        this.dashboard = dashboard;
        this.messages = messages;
        this.jdbc = jdbc;
    }

    @GetMapping("/api/v1/dashboard/summary")
    public DashboardService.Summary summary(@RequestParam Long warehouseId) {
        return dashboard.summary(warehouseId);
    }

    @GetMapping("/api/v1/reports")
    public List<ReportInfo> catalog() {
        return ReportService.CODES.stream()
                .map(c -> new ReportInfo(c, messages.get("report." + c), messages.get("report." + c + ".description"))).toList();
    }

    /** format=json (default), xlsx or pdf; the file name is the report code, the warehouse and the end date. */
    @GetMapping("/api/v1/reports/{code}")
    public ResponseEntity<?> run(@PathVariable String code, @RequestParam Long warehouseId,
                                 @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate fromDate,
                                 @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate toDate,
                                 @RequestParam(required = false) String groupBy,
                                 @RequestParam(required = false) Integer days,
                                 @RequestParam(required = false) Long ownerId,
                                 @RequestParam(defaultValue = "json") String format) {
        ReportResult r = reports.run(code, new ReportService.Params(warehouseId, fromDate, toDate, groupBy, days, ownerId));
        if (!"xlsx".equals(format) && !"pdf".equals(format)) {
            return ResponseEntity.ok(r);
        }
        String by = userName();
        String base = code + "-" + warehouseCode(warehouseId) + "-"
                + (toDate != null ? toDate : LocalDate.now(ReportService.BUSINESS_ZONE)).format(DateTimeFormatter.BASIC_ISO_DATE);
        boolean xlsx = "xlsx".equals(format);
        byte[] body = xlsx ? exporter.xlsx(r, by) : exporter.pdf(r, by);
        return ResponseEntity.ok().contentType(xlsx ? XLSX : MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(base + (xlsx ? ".xlsx" : ".pdf")).build().toString())
                .body(body);
    }

    private String userName() {
        List<String> r = jdbc.queryForList("select full_name from users where id = ?", String.class, CurrentUser.require().id());
        return r.isEmpty() ? CurrentUser.require().username() : r.get(0);
    }

    private String warehouseCode(Long id) {
        List<String> r = jdbc.queryForList("select code from warehouses where id = ?", String.class, id);
        return r.isEmpty() ? String.valueOf(id) : r.get(0);
    }
}
