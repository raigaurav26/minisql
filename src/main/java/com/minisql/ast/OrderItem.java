package com.minisql.ast;

import java.util.Objects;

/** One {@code ORDER BY} key. */
public record OrderItem(Expr expr, boolean descending) {
    public OrderItem {
        Objects.requireNonNull(expr, "expr");
    }

    public String toSql() {
        return expr.toSql() + (descending ? " DESC" : " ASC");
    }
}
