package com.minisql.catalog;

import com.minisql.types.DataType;

import java.util.Objects;

/** A named, typed column. Names are stored lower case, like unquoted SQL identifiers. */
public record Column(String name, DataType type) {
    public Column {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(type, "type");
        if (name.isBlank()) {
            throw new IllegalArgumentException("Column name must not be blank");
        }
    }

    @Override
    public String toString() {
        return name + " " + type;
    }
}
