package com.minisql.exec;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Drops rows that equal an earlier row, keeping the first. Two NULLs count as equal here, as
 * SQL's DISTINCT requires (unlike {@code NULL = NULL}, which is NULL).
 */
public final class Distinct implements Operator {

    private final Operator child;
    private Set<RowKey> seen;

    public Distinct(Operator child) {
        this.child = child;
    }

    @Override
    public List<Operator> children() {
        return List.of(child);
    }

    @Override
    public List<BoundColumn> columns() {
        return child.columns();
    }

    @Override
    public void open() {
        child.open();
        seen = new HashSet<>();
    }

    @Override
    public Object[] next() {
        Object[] row;
        while ((row = child.next()) != null) {
            if (seen.add(RowKey.of(row))) {
                return row;
            }
        }
        return null;
    }

    @Override
    public void close() {
        seen = null;
        child.close();
    }
}
