package com.minisql.exec;

import com.minisql.catalog.Column;
import com.minisql.catalog.Table;

import java.util.Iterator;
import java.util.List;

/** Reads every row of a table. Columns are qualified with the table's alias, or its name. */
public final class TableScan implements Operator {

    private final Table table;
    private final List<BoundColumn> columns;
    private Iterator<Object[]> rows;

    public TableScan(Table table, String visibleName) {
        this.table = table;
        this.columns = table.schema().columns().stream()
                .map((Column c) -> new BoundColumn(visibleName, c.name(), c.type()))
                .toList();
    }

    @Override
    public List<BoundColumn> columns() {
        return columns;
    }

    @Override
    public String describe() {
        return "TableScan(" + table.name() + (columns.isEmpty() || columns.get(0).table().equals(table.name()) ? "" : " AS " + columns.get(0).table()) + ")";
    }

    @Override
    public void open() {
        rows = table.rows().iterator();
    }

    @Override
    public Object[] next() {
        return rows.hasNext() ? rows.next() : null;
    }

    @Override
    public void close() {
        rows = null;
    }
}
