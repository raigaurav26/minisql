package com.minisql.exec;

import java.util.List;

/**
 * Reads the rows of a WITH query. The query is planned in place, like a view, and its columns are
 * re-labelled with the name (or alias) the outer query uses for it.
 */
public final class CteScan implements Operator {

    private final Operator child;
    private final String name;
    private final String visibleName;
    private final List<BoundColumn> columns;

    public CteScan(Operator child, String name, String visibleName) {
        this.child = child;
        this.name = name;
        this.visibleName = visibleName;
        this.columns = child.columns().stream()
                .map(c -> new BoundColumn(visibleName, c.name(), c.type()))
                .toList();
    }

    @Override
    public List<BoundColumn> columns() {
        return columns;
    }

    @Override
    public List<Operator> children() {
        return List.of(child);
    }

    @Override
    public String describe() {
        return "CteScan(" + name + (name.equals(visibleName) ? "" : " AS " + visibleName) + ")";
    }

    @Override
    public void open() {
        child.open();
    }

    @Override
    public Object[] next() {
        return child.next();
    }

    @Override
    public void close() {
        child.close();
    }
}
