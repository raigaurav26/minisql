package com.minisql.catalog;

import java.util.List;

/** Where the engine finds tables by name. */
public interface Catalog {

    /** The table with this name, or a {@link com.minisql.error.CatalogException} if there is none. */
    Table table(String name);

    /** Names of all tables, sorted. */
    List<String> tableNames();
}
