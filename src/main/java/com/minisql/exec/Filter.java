package com.minisql.exec;

import java.util.List;

/** Passes on rows where the predicate is TRUE. Rows where it is FALSE or NULL are dropped. */
public final class Filter implements Operator {

    private final Operator child;
    private final CompiledExpr predicate;

    public Filter(Operator child, CompiledExpr predicate) {
        this.child = child;
        this.predicate = predicate;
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
        return "Filter(" + predicate.label() + ")";
    }

    @Override
    public void open() {
        child.open();
    }

    @Override
    public Object[] next() {
        Object[] row;
        while ((row = child.next()) != null) {
            if (Boolean.TRUE.equals(predicate.evaluate(row))) {
                return row;
            }
        }
        return null;
    }

    @Override
    public void close() {
        child.close();
    }
}
