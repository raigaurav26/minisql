package com.minisql.exec;

import java.util.List;

/**
 * Wraps an operator for {@code EXPLAIN ANALYZE}: counts the rows it returns and the time spent in
 * its {@code open()} and {@code next()} calls. The time includes its inputs, because a parent's
 * {@code next()} calls its children.
 */
final class Analyzed implements Operator {

    private final Operator inner;
    private long rows;
    private long nanos;

    Analyzed(Operator inner) {
        this.inner = inner;
    }

    long rows() {
        return rows;
    }

    long nanos() {
        return nanos;
    }

    @Override
    public List<BoundColumn> columns() {
        return inner.columns();
    }

    @Override
    public List<Operator> children() {
        return inner.children();
    }

    @Override
    public String describe() {
        return inner.describe();
    }

    @Override
    public void open() {
        long start = System.nanoTime();
        try {
            inner.open();
        } finally {
            nanos += System.nanoTime() - start;
        }
    }

    @Override
    public Object[] next() {
        long start = System.nanoTime();
        try {
            Object[] row = inner.next();
            if (row != null) {
                rows++;
            }
            return row;
        } finally {
            nanos += System.nanoTime() - start;
        }
    }

    @Override
    public void close() {
        inner.close();
    }
}
