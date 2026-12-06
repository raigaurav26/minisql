package com.minisql.exec;

import java.util.List;

/** One row with no columns, the input of a query without FROM such as {@code SELECT 1 + 1}. */
public final class SingleRow implements Operator {

    private boolean done;

    @Override
    public List<BoundColumn> columns() {
        return List.of();
    }

    @Override
    public void open() {
        done = false;
    }

    @Override
    public Object[] next() {
        if (done) {
            return null;
        }
        done = true;
        return new Object[0];
    }

    @Override
    public void close() {
    }
}
