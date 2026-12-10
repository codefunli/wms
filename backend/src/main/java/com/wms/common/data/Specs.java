package com.wms.common.data;

import java.util.Objects;
import org.springframework.data.jpa.domain.Specification;

/** Small helpers to build optional filters for JpaSpecificationExecutor queries. */
public final class Specs {

    private Specs() {
    }

    public static <T> Specification<T> all() {
        return (root, query, cb) -> cb.conjunction();
    }

    /** field = value, or no filter when value is null. */
    public static <T> Specification<T> eq(String field, Object value) {
        return value == null ? all() : (root, query, cb) -> cb.equal(root.get(field), value);
    }

    /** Case-insensitive "contains" over several string fields, or no filter when q is blank. */
    public static <T> Specification<T> search(String q, String... fields) {
        if (q == null || q.isBlank()) {
            return all();
        }
        String like = "%" + q.trim().toLowerCase() + "%";
        return (root, query, cb) -> cb.or(java.util.Arrays.stream(fields)
                .map(f -> cb.like(cb.lower(root.get(f)), like))
                .toArray(jakarta.persistence.criteria.Predicate[]::new));
    }

    /** Excludes the row being updated when checking uniqueness. */
    public static <T> Specification<T> notId(Long id) {
        return id == null ? all() : (root, query, cb) -> cb.notEqual(root.get("id"), id);
    }

    public static String trimToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    public static boolean same(Object a, Object b) {
        return Objects.equals(a, b);
    }
}
