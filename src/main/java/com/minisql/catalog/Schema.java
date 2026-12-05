package com.minisql.catalog;

import com.minisql.error.CatalogException;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.stream.Collectors;

/** The ordered columns of a table, with lookup by name. */
public final class Schema {

    private final List<Column> columns;
    private final Map<String, Integer> index = new HashMap<>();

    public Schema(List<Column> columns) {
        this.columns = List.copyOf(columns);
        if (this.columns.isEmpty()) {
            throw new IllegalArgumentException("A table needs at least one column");
        }
        for (int i = 0; i < this.columns.size(); i++) {
            String name = this.columns.get(i).name();
            if (index.putIfAbsent(name, i) != null) {
                throw new CatalogException("Duplicate column name '" + name + "'");
            }
        }
    }

    public List<Column> columns() {
        return columns;
    }

    public int size() {
        return columns.size();
    }

    public Column column(int i) {
        return columns.get(i);
    }

    /** Position of a column, or empty if there is no such column. */
    public OptionalInt find(String name) {
        Integer i = index.get(name);
        return i == null ? OptionalInt.empty() : OptionalInt.of(i);
    }

    /** Position of a column, or a {@link CatalogException} naming the columns that do exist. */
    public int indexOf(String name) {
        Integer i = index.get(name);
        if (i == null) {
            throw new CatalogException("Unknown column '" + name + "' (columns: " + names() + ")");
        }
        return i;
    }

    private String names() {
        return columns.stream().map(Column::name).collect(Collectors.joining(", "));
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Schema s && s.columns.equals(columns);
    }

    @Override
    public int hashCode() {
        return columns.hashCode();
    }

    @Override
    public String toString() {
        return "(" + columns.stream().map(Column::toString).collect(Collectors.joining(", ")) + ")";
    }
}
