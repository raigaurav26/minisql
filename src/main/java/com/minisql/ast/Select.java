package com.minisql.ast;

import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * A parsed {@code SELECT} statement.
 *
 * <p>Optional parts are {@code null} (or an empty list) when absent. {@code from} is {@code null}
 * for queries like {@code SELECT 1 + 1}.
 */
public record Select(
        boolean distinct,
        List<SelectItem> items,
        FromItem from,
        Expr where,
        List<Expr> groupBy,
        Expr having,
        List<OrderItem> orderBy,
        Expr limit,
        Expr offset) implements Statement {

    public Select {
        items = List.copyOf(items);
        groupBy = List.copyOf(groupBy);
        orderBy = List.copyOf(orderBy);
        if (items.isEmpty()) {
            throw new IllegalArgumentException("SELECT needs at least one item");
        }
        if (from == null && items.stream().anyMatch(i -> i.expr() instanceof Expr.Star)) {
            throw new IllegalArgumentException("SELECT * needs a FROM clause");
        }
        Objects.requireNonNull(items);
    }

    @Override
    public String toSql() {
        StringBuilder sb = new StringBuilder("SELECT ");
        if (distinct) {
            sb.append("DISTINCT ");
        }
        sb.append(items.stream().map(SelectItem::toSql).collect(Collectors.joining(", ")));
        if (from != null) {
            sb.append(" FROM ").append(from.toSql());
        }
        if (where != null) {
            sb.append(" WHERE ").append(where.toSql());
        }
        if (!groupBy.isEmpty()) {
            sb.append(" GROUP BY ").append(Names.join(groupBy));
        }
        if (having != null) {
            sb.append(" HAVING ").append(having.toSql());
        }
        if (!orderBy.isEmpty()) {
            sb.append(" ORDER BY ").append(orderBy.stream().map(OrderItem::toSql).collect(Collectors.joining(", ")));
        }
        if (limit != null) {
            sb.append(" LIMIT ").append(limit.toSql());
        }
        if (offset != null) {
            sb.append(" OFFSET ").append(offset.toSql());
        }
        return sb.toString();
    }
}
