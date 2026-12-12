package com.wms.report;

import java.util.List;

/**
 * A report as a table: the same object is rendered by the web, written to Excel and printed to PDF, so the three
 * always agree. Labels are already translated for the caller's language; values stay raw (numbers, ISO dates).
 */
public record ReportResult(String code, String title, String subtitle, List<Column> columns, List<List<Object>> rows,
                           List<SummaryItem> summary) {

    /** How a column is formatted. PERCENT values are 0–100. */
    public enum ColumnType { TEXT, CODE, QTY, INT, PERCENT, DATE, DATETIME, DECIMAL }

    public record Column(String key, String label, ColumnType type) {
    }

    public record SummaryItem(String key, String label, Object value, ColumnType type) {
    }
}
