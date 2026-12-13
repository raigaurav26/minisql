package com.minisql.exec;

import java.util.List;

/** Computes the select list: one output value per expression for each input row. */
public final class Project implements Operator {

    private final Operator child;
    private final List<CompiledExpr> exprs;
    private final List<BoundColumn> columns;

    public Project(Operator child, List<CompiledExpr> exprs, List<BoundColumn> columns) {
        if (exprs.size() != columns.size()) {
            throw new IllegalArgumentException("one column per expression");
        }
        this.child = child;
        this.exprs = List.copyOf(exprs);
        this.columns = List.copyOf(columns);
    }

    @Override
    public List<Operator> children() {
        return List.of(child);
    }

    @Override
    public List<BoundColumn> columns() {
        return columns;
    }

    @Override
    public String describe() {
        return "Project(" + columns.stream().map(BoundColumn::name).collect(java.util.stream.Collectors.joining(", ")) + ")";
    }

    @Override
    public void open() {
        child.open();
    }

    @Override
    public Object[] next() {
        Object[] in = child.next();
        if (in == null) {
            return null;
        }
        Object[] out = new Object[exprs.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = exprs.get(i).evaluate(in);
        }
        return out;
    }

    @Override
    public void close() {
        child.close();
    }
}
