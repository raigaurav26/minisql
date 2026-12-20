package com.minisql.ast;

import java.util.Objects;

/** One named query of a {@code WITH} clause: {@code name AS (SELECT ...)}. */
public record Cte(String name, Select query) {
    public Cte {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(query, "query");
    }

    public String toSql() {
        return Names.quote(name) + " AS (" + query.toSql() + ")";
    }
}
