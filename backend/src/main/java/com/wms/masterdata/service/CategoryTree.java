package com.wms.masterdata.service;

import java.util.HashSet;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Category hierarchy lookups used by rule matching: a rule on a category also covers its sub-categories. */
@Component
public class CategoryTree {

    private final JdbcTemplate jdbc;

    public CategoryTree(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** The category itself and all its ancestors; empty when the product has no category. */
    public Set<Long> selfAndAncestors(Long categoryId) {
        if (categoryId == null) {
            return Set.of();
        }
        return new HashSet<>(jdbc.queryForList("""
                with recursive up(id, parent_id, depth) as (
                  select id, parent_id, 0 from categories where id = ?
                  union all
                  select c.id, c.parent_id, up.depth + 1 from categories c join up on c.id = up.parent_id where up.depth < 20
                )
                select id from up""", Long.class, categoryId));
    }
}
