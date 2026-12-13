package com.wms.common.sequence;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Document numbers {prefix}-{yyyyMMdd}-{0000} from document_sequences (design doc 8.14).
 * Runs inside the caller's transaction, so a rolled-back document does not consume a number;
 * the row lock taken by the upsert serializes concurrent callers for the same prefix and day.
 */
@Service
public class DocumentNumberService {

    /** Business day boundaries follow the warehouse time zone, not UTC. */
    private static final ZoneId ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final DateTimeFormatter DAY = DateTimeFormatter.BASIC_ISO_DATE;

    private final JdbcTemplate jdbc;

    public DocumentNumberService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public String next(String prefix) {
        LocalDate today = LocalDate.now(ZONE);
        Integer value = jdbc.queryForObject("""
                insert into document_sequences (prefix, seq_date, last_value) values (?, ?, 1)
                on conflict (prefix, seq_date) do update set last_value = document_sequences.last_value + 1
                returning last_value
                """, Integer.class, prefix, today);
        return "%s-%s-%04d".formatted(prefix, today.format(DAY), value);
    }
}
