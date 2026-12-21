package com.minisql.ast;

import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

/** {@code CREATE TABLE [IF NOT EXISTS] name (column type, ...)}. */
public record CreateTable(String name, List<ColumnDef> columns, boolean ifNotExists) implements Statement {
    public CreateTable {
        Objects.requireNonNull(name, "name");
        columns = List.copyOf(columns);
    }

    @Override
    public String toSql() {
        return "CREATE TABLE " + (ifNotExists ? "IF NOT EXISTS " : "") + Names.quote(name) + " ("
                + columns.stream().map(ColumnDef::toSql).collect(Collectors.joining(", ")) + ")";
    }
}
