package com.minisql.catalog;

import java.util.List;
import java.util.Objects;

/**
 * A loaded table: its schema and rows. Each row is an {@code Object[]} with one value per column,
 * in schema order. Rows must not be modified.
 */
public record Table(String name, Schema schema, List<Object[]> rows) {
    public Table {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(schema, "schema");
        rows = List.copyOf(rows);
        for (Object[] row : rows) {
            if (row.length != schema.size()) {
                throw new IllegalArgumentException("Row has " + row.length + " values but table has " + schema.size() + " columns");
            }
        }
    }

    public int rowCount() {
        return rows.size();
    }
}
