package com.minisql.ast;

import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * {@code INSERT INTO table [(column, ...)] VALUES (...), ...} or {@code INSERT INTO table [(column, ...)] SELECT ...}.
 * Exactly one of {@code values} (non-empty) and {@code query} (non-null) is given. An empty
 * {@code columns} list means every column of the table, in table order.
 */
public record Insert(String table, List<String> columns, List<List<Expr>> values, Select query) implements Statement {
    public Insert {
        Objects.requireNonNull(table, "table");
        columns = List.copyOf(columns);
        values = values.stream().map(List::copyOf).toList();
        if (values.isEmpty() == (query == null)) {
            throw new IllegalArgumentException("An INSERT needs either VALUES or a query, not both");
        }
    }

    @Override
    public String toSql() {
        StringBuilder sb = new StringBuilder("INSERT INTO ").append(Names.quote(table));
        if (!columns.isEmpty()) {
            sb.append(" (").append(columns.stream().map(Names::quote).collect(Collectors.joining(", "))).append(")");
        }
        if (query != null) {
            return sb.append(" ").append(query.toSql()).toString();
        }
        return sb.append(" VALUES ")
                .append(values.stream().map(row -> "(" + Names.join(row) + ")").collect(Collectors.joining(", ")))
                .toString();
    }
}
