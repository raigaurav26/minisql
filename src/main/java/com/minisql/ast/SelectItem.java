package com.minisql.ast;

import java.util.Objects;

/** One entry of the select list: an expression with an optional alias. */
public record SelectItem(Expr expr, String alias) {
    public SelectItem {
        Objects.requireNonNull(expr, "expr");
        if (alias != null && expr instanceof Expr.Star) {
            throw new IllegalArgumentException("* cannot have an alias");
        }
    }

    public String toSql() {
        return alias == null ? expr.toSql() : expr.toSql() + " AS " + Names.quote(alias);
    }
}
