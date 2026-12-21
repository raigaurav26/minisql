package com.minisql.catalog;

import com.minisql.error.CatalogException;

import java.util.List;

/** Where the engine finds tables by name. A catalog may also be writable. */
public interface Catalog {

    /** The table with this name, or a {@link com.minisql.error.CatalogException} if there is none. */
    Table table(String name);

    /** Names of all tables, sorted. */
    List<String> tableNames();

    /** Creates an empty table. Fails if a table with this name exists. */
    default void createTable(String name, List<Column> columns) {
        throw new CatalogException("This catalog is read-only, so CREATE TABLE is not possible");
    }

    /**
     * Appends rows to a table, all or none. Each row has one value per column, in schema order, of
     * the column's Java type or {@code null}.
     */
    default void insert(String name, List<Object[]> rows) {
        throw new CatalogException("This catalog is read-only, so INSERT is not possible");
    }
}
