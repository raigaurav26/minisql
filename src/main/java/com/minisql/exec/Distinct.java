package com.minisql.exec;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Drops rows that equal an earlier row, keeping the first. Two NULLs count as equal here, as
 * SQL's DISTINCT requires (unlike {@code NULL = NULL}, which is NULL).
 */
public final class Distinct implements Operator {

    /** Row wrapper with value-based equality. */
    private record RowKey(Object[] values) {
        @Override
        public boolean equals(Object o) {
            return o instanceof RowKey k && Arrays.equals(values, k.values);
        }

        @Override
        public int hashCode() {
            return Arrays.hashCode(values);
        }
    }

    private final Operator child;
    private Set<RowKey> seen;

    public Distinct(Operator child) {
        this.child = child;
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
            if (seen.add(new RowKey(normalize(row)))) {
                return row;
            }
        }
        return null;
    }

    /** -0.0 and 0.0 are the same number in SQL but not to {@link Double#equals}. */
    private static Object[] normalize(Object[] row) {
        Object[] copy = row;
        for (int i = 0; i < row.length; i++) {
            if (row[i] instanceof Double d && d == 0.0 && Double.doubleToRawLongBits(d) != 0L) {
                if (copy == row) {
                    copy = row.clone();
                }
                copy[i] = 0.0;
            }
        }
        return copy;
    }

    @Override
    public void close() {
        seen = null;
        child.close();
    }
}
