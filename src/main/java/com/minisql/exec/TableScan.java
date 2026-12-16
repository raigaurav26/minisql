package com.minisql.exec;

import com.minisql.catalog.Column;
import com.minisql.catalog.Table;

import java.util.Iterator;
import java.util.List;

/**
 * Reads every row of a table. Columns are qualified with the table's alias, or its name.
 *
 * <p>With a column list (projection pruning) each row is cut down to just those columns, so joins,
 * sorts and hash tables above the scan carry less data.
 */
public final class TableScan implements Operator {

    private final Table table;
    private final String visibleName;
    private final List<BoundColumn> columns;
    private final int[] keep;
    private Iterator<Object[]> rows;

    public TableScan(Table table, String visibleName) {
        this(table, visibleName, null);
    }

    /** @param only names of the columns to return, or {@code null} for all of them */
    public TableScan(Table table, String visibleName, List<String> only) {
        this.table = table;
        this.visibleName = visibleName;
        List<Column> all = table.schema().columns();
        if (only == null || only.size() == all.size()) {
            this.keep = null;
            this.columns = all.stream().map((Column c) -> new BoundColumn(visibleName, c.name(), c.type())).toList();
        } else {
            this.keep = new int[only.size()];
            List<BoundColumn> cols = new java.util.ArrayList<>();
            int k = 0;
            for (int i = 0; i < all.size(); i++) {
                if (only.contains(all.get(i).name())) {
                    keep[k++] = i;
                    cols.add(new BoundColumn(visibleName, all.get(i).name(), all.get(i).type()));
                }
            }
            if (k != keep.length) {
                throw new IllegalArgumentException("Unknown column in " + only + " for table " + table.name());
            }
            this.columns = List.copyOf(cols);
        }
    }

    @Override
    public List<BoundColumn> columns() {
        return columns;
    }

    @Override
    public String describe() {
        String name = table.name() + (visibleName.equals(table.name()) ? "" : " AS " + visibleName);
        if (keep == null) {
            return "TableScan(" + name + ")";
        }
        return "TableScan(" + name + "; columns: "
                + (columns.isEmpty() ? "none" : columns.stream().map(BoundColumn::name).collect(java.util.stream.Collectors.joining(", "))) + ")";
    }

    @Override
    public void open() {
        rows = table.rows().iterator();
    }

    @Override
    public Object[] next() {
        if (!rows.hasNext()) {
            return null;
        }
        Object[] row = rows.next();
        if (keep == null) {
            return row;
        }
        Object[] out = new Object[keep.length];
        for (int i = 0; i < keep.length; i++) {
            out[i] = row[keep[i]];
        }
        return out;
    }

    @Override
    public void close() {
        rows = null;
    }
}
