package com.wms.common.label;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * GS1-128 element strings, as printed on carton and pallet labels across the supply chain.
 * Supported AIs: 00 SSCC, 01/02 GTIN, 10 lot, 11 production date, 15/17 best-before/expiry, 21 serial,
 * 37 count, 240 additional product id, 400 order no.
 */
public final class Gs1 {

    /** Group separator that scanners send for FNC1 between variable-length fields. */
    public static final char GS = '\u001D';
    private static final DateTimeFormatter YYMMDD = DateTimeFormatter.ofPattern("yyMMdd");
    private static final Map<String, Integer> FIXED = Map.of("00", 18, "01", 14, "02", 14, "11", 6, "15", 6, "17", 6);
    private static final Map<String, Integer> VARIABLE = Map.of("10", 20, "21", 20, "37", 8, "240", 30, "400", 30);

    private Gs1() {
    }

    /** Parsed content of a scanned GS1-128 barcode. */
    public record Parsed(String gtin, String lot, LocalDate expiry, LocalDate productionDate, Integer count,
                         String productId, String sscc, String serial) {
    }

    /**
     * Builds the human-readable form "(01)…(17)…(10)…" used by barcode encoders (OpenPDF UCC mode, ZPL mode D),
     * which insert FNC1 themselves. Fixed-length fields come first and the lot last, so the fewest separators are needed.
     */
    public static String humanReadable(String gtin14, String sku, String lot, LocalDate expiry, Integer count) {
        StringBuilder sb = new StringBuilder();
        if (gtin14 != null) {
            sb.append("(01)").append(gtin14);
        }
        if (expiry != null) {
            sb.append("(17)").append(expiry.format(YYMMDD));
        }
        if (gtin14 == null && sku != null) {
            sb.append("(240)").append(sku.length() > 30 ? sku.substring(0, 30) : sku);
        }
        if (count != null && count > 0 && count < 100_000_000) {
            sb.append("(37)").append(count);
        }
        if (lot != null && !lot.isBlank()) {
            sb.append("(10)").append(lot.length() > 20 ? lot.substring(0, 20) : lot);
        }
        return sb.toString();
    }

    /** A product barcode that is a valid EAN-8/UPC-A/EAN-13/GTIN-14, as GTIN-14; otherwise null. */
    public static String gtin14(String barcode) {
        if (barcode == null || !barcode.matches("\\d{8}|\\d{12}|\\d{13}|\\d{14}")) {
            return null;
        }
        String g = "0".repeat(14 - barcode.length()) + barcode;
        return checkDigit(g.substring(0, 13)) == g.charAt(13) - '0' ? g : null;
    }

    public static int checkDigit(String first13) {
        int sum = 0;
        for (int i = 0; i < first13.length(); i++) {
            int d = first13.charAt(first13.length() - 1 - i) - '0';
            sum += i % 2 == 0 ? d * 3 : d;
        }
        return (10 - sum % 10) % 10;
    }

    /**
     * Parses a scan: either "]C1" + raw data with GS separators (what scanners send), or the human-readable
     * form with parentheses (typed by hand). Returns null when the text is not GS1.
     */
    public static Parsed parse(String scan) {
        if (scan == null) {
            return null;
        }
        String s = scan.trim();
        Map<String, String> ai = new LinkedHashMap<>();
        if (s.startsWith("(")) {
            var m = java.util.regex.Pattern.compile("\\((\\d{2,4})\\)([^(]*)").matcher(s);
            int end = 0;
            while (m.find()) {
                if (m.start() != end) {
                    return null;
                }
                ai.put(m.group(1), m.group(2));
                end = m.end();
            }
            if (end != s.length() || ai.isEmpty()) {
                return null;
            }
        } else if (s.startsWith("]C1") || s.indexOf(GS) >= 0) {
            String d = s.startsWith("]C1") ? s.substring(3) : s;
            int i = 0;
            while (i < d.length()) {
                if (d.charAt(i) == GS) {
                    i++;
                    continue;
                }
                String key = null;
                for (int len = 2; len <= 3 && key == null; len++) {
                    if (i + len <= d.length()) {
                        String k = d.substring(i, i + len);
                        if (FIXED.containsKey(k) || VARIABLE.containsKey(k)) {
                            key = k;
                        }
                    }
                }
                if (key == null) {
                    return null;
                }
                i += key.length();
                int stop;
                if (FIXED.containsKey(key)) {
                    stop = Math.min(d.length(), i + FIXED.get(key));
                } else {
                    int gs = d.indexOf(GS, i);
                    stop = gs < 0 ? d.length() : gs;
                }
                ai.put(key, d.substring(i, stop));
                i = stop;
            }
        } else {
            return null;
        }
        String gtin = ai.getOrDefault("01", ai.get("02"));
        String exp = ai.getOrDefault("17", ai.get("15"));
        String count = ai.get("37");
        return new Parsed(gtin, ai.get("10"), date(exp), date(ai.get("11")),
                count != null && count.matches("\\d{1,8}") ? Integer.valueOf(count) : null,
                ai.get("240"), ai.get("00"), ai.get("21"));
    }

    /** YYMMDD; DD = 00 means the last day of the month (GS1 general specifications 3.4.7). */
    static LocalDate date(String yymmdd) {
        if (yymmdd == null || !yymmdd.matches("\\d{6}")) {
            return null;
        }
        int yy = Integer.parseInt(yymmdd.substring(0, 2));
        int mm = Integer.parseInt(yymmdd.substring(2, 4));
        int dd = Integer.parseInt(yymmdd.substring(4, 6));
        // GS1 century rule simplified: 00–49 → 20xx, 50–99 → 19xx
        int year = yy < 50 ? 2000 + yy : 1900 + yy;
        try {
            LocalDate first = LocalDate.of(year, mm, 1);
            return dd == 0 ? first.withDayOfMonth(first.lengthOfMonth()) : first.withDayOfMonth(dd);
        } catch (RuntimeException e) {
            return null;
        }
    }
}
