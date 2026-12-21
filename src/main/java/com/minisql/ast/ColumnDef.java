package com.minisql.ast;

import com.minisql.types.DataType;

import java.util.Locale;
import java.util.Objects;

/** One column in {@code CREATE TABLE}: a name and a type. */
public record ColumnDef(String name, DataType type) {
    public ColumnDef {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(type, "type");
    }

    public String toSql() {
        return Names.quote(name) + " " + type.name().toLowerCase(Locale.ROOT);
    }
}
