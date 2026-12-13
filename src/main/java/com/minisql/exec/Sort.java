package com.minisql.exec;

import com.minisql.types.Values;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;

/**
 * Sorts all input rows by one or more keys. The sort is stable, so rows with equal keys keep
 * their input order, and NULLs come last whether the key is ascending or descending.
 *
 * <p>Sorting needs every row before it can return the first one, so {@link #open()} reads the
 * whole input into memory.
 */
public final class Sort implements Operator {

    /** Sort by the value at {@code column}, descending if {@code descending}. */
    public record Key(int column, boolean descending) {
    }

    private final Operator child;
    private final Comparator<Object[]> comparator;
    private final List<Key> keys;
    private Iterator<Object[]> sorted;

    public Sort(Operator child, List<Key> keys) {
        if (keys.isEmpty()) {
            throw new IllegalArgumentException("Sort needs at least one key");
        }
        this.child = child;
        this.keys = List.copyOf(keys);
        this.comparator = comparator(this.keys);
    }

    private static Comparator<Object[]> comparator(List<Key> keys) {
        return (a, b) -> {
            for (Key k : keys) {
                Object x = a[k.column()];
                Object y = b[k.column()];
                int c;
                if (x == null || y == null) {
                    c = x == null ? (y == null ? 0 : 1) : -1; // NULLs last in both directions
                } else {
                    c = Values.compare(x, y);
                    if (k.descending()) {
                        c = -c;
                    }
                }
                if (c != 0) {
                    return c;
                }
            }
            return 0;
        };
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
    public String describe() {
        List<BoundColumn> cols = child.columns();
        return "Sort(" + keys.stream().map(k -> cols.get(k.column()).name() + (k.descending() ? " DESC" : ""))
                .collect(java.util.stream.Collectors.joining(", ")) + ")";
    }

    @Override
    public void open() {
        child.open();
        List<Object[]> rows = new ArrayList<>();
        Object[] row;
        while ((row = child.next()) != null) {
            rows.add(row);
        }
        rows.sort(comparator); // List.sort is a stable merge sort
        sorted = rows.iterator();
    }

    @Override
    public Object[] next() {
        return sorted.hasNext() ? sorted.next() : null;
    }

    @Override
    public void close() {
        sorted = null;
        child.close();
    }
}
