package com.minisql.exec;

import java.util.Arrays;

/**
 * Row values with value-based equality, for hashing rows (DISTINCT, GROUP BY). Two NULLs are
 * equal, and {@code -0.0} equals {@code 0.0}.
 */
record RowKey(Object[] values) {

    static RowKey of(Object[] values) {
        Object[] copy = values;
        for (int i = 0; i < values.length; i++) {
            if (values[i] instanceof Double d && d == 0.0 && Double.doubleToRawLongBits(d) != 0L) {
                if (copy == values) {
                    copy = values.clone();
                }
                copy[i] = 0.0;
            }
        }
        return new RowKey(copy);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof RowKey k && Arrays.equals(values, k.values);
    }

    @Override
    public int hashCode() {
        return Arrays.hashCode(values);
    }
}
