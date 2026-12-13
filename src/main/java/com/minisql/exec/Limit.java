package com.minisql.exec;

import java.util.List;

/**
 * Skips {@code offset} rows, then returns at most {@code limit} rows. Once the limit is reached
 * it stops asking its child for rows, so {@code LIMIT 1} over a scan reads only what it needs.
 */
public final class Limit implements Operator {

    /** Use as {@code limit} for "no limit" ({@code OFFSET} without {@code LIMIT}). */
    public static final long NONE = -1;

    private final Operator child;
    private final long limit;
    private final long offset;
    private long returned;
    private boolean skipped;

    public Limit(Operator child, long limit, long offset) {
        if (limit < NONE || offset < 0) {
            throw new IllegalArgumentException("limit and offset must not be negative");
        }
        this.child = child;
        this.limit = limit;
        this.offset = offset;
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
        return "Limit(" + (limit == NONE ? "" : String.valueOf(limit)) + (offset == 0 ? "" : (limit == NONE ? "" : " ") + "OFFSET " + offset) + ")";
    }

    @Override
    public void open() {
        child.open();
        returned = 0;
        skipped = false;
    }

    @Override
    public Object[] next() {
        if (limit != NONE && returned >= limit) {
            return null;
        }
        if (!skipped) {
            skipped = true;
            for (long i = 0; i < offset; i++) {
                if (child.next() == null) {
                    return null;
                }
            }
        }
        Object[] row = child.next();
        if (row != null) {
            returned++;
        }
        return row;
    }

    @Override
    public void close() {
        child.close();
    }
}
