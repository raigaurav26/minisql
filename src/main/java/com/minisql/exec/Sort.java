package com.minisql.exec;

import com.minisql.types.Values;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.PriorityQueue;

/**
 * Sorts all input rows by one or more keys. The sort is stable, so rows with equal keys keep
 * their input order, and NULLs come last whether the key is ascending or descending.
 *
 * <p>Sorting needs every row before it can return the first one, so {@link #open()} reads the
 * whole input. With a {@code top} count (from {@code ORDER BY ... LIMIT n}) it keeps only the best
 * {@code top} rows in a heap while reading, which takes O(rows x log top) time and O(top) memory
 * instead of sorting everything.
 */
public final class Sort implements Operator {

    /** Sort by the value at {@code column}, descending if {@code descending}. */
    public record Key(int column, boolean descending) {
    }

    private final Operator child;
    private final Comparator<Object[]> comparator;
    private final List<Key> keys;
    private final long top;
    private Iterator<Object[]> sorted;

    public Sort(Operator child, List<Key> keys) {
        this(child, keys, NO_TOP);
    }

    /** No top count: sort every row. */
    public static final long NO_TOP = -1;

    /** @param top keep only this many first rows, or {@link #NO_TOP} */
    public Sort(Operator child, List<Key> keys, long top) {
        if (top < NO_TOP) {
            throw new IllegalArgumentException("top must not be negative");
        }
        this.top = top;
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
                .collect(java.util.stream.Collectors.joining(", ")) + (top == NO_TOP ? "" : "; top " + top) + ")";
    }

    @Override
    public void open() {
        child.open();
        if (top != NO_TOP) {
            sorted = topRows().iterator();
            return;
        }
        List<Object[]> rows = new ArrayList<>();
        Object[] row;
        while ((row = child.next()) != null) {
            rows.add(row);
        }
        rows.sort(comparator); // List.sort is a stable merge sort
        sorted = rows.iterator();
    }

    /** A row and its input position; the position breaks ties, which keeps the result stable. */
    private record Numbered(Object[] row, long seq) {
    }

    private List<Object[]> topRows() {
        if (top == 0) {
            return List.of();
        }
        Comparator<Numbered> order = Comparator.<Numbered, Object[]>comparing(Numbered::row, comparator)
                .thenComparingLong(Numbered::seq);
        // a max-heap: its head is the worst of the rows kept so far
        PriorityQueue<Numbered> heap = new PriorityQueue<>(order.reversed());
        Object[] row;
        long seq = 0;
        while ((row = child.next()) != null) {
            Numbered n = new Numbered(row, seq++);
            if (heap.size() < top) {
                heap.add(n);
            } else if (order.compare(n, heap.peek()) < 0) {
                heap.poll();
                heap.add(n);
            }
        }
        List<Numbered> kept = new ArrayList<>(heap);
        kept.sort(order);
        return kept.stream().map(Numbered::row).toList();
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
