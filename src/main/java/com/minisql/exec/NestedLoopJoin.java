package com.minisql.exec;

import com.minisql.ast.FromItem.JoinType;

import java.util.ArrayList;
import java.util.List;

/**
 * Joins by comparing every left row with every right row. Works for any condition (or none, for
 * CROSS JOIN) and costs O(left x right). The right input is read into memory once in {@link #open()}.
 * For LEFT JOIN, a left row with no match is returned once with NULLs for the right columns.
 */
public final class NestedLoopJoin implements Operator {

    private final Operator left;
    private final Operator right;
    private final JoinType type;
    private final CompiledExpr condition;
    private final List<BoundColumn> columns;
    private final int rightWidth;

    private List<Object[]> rightRows;
    private Object[] current;
    private int position;
    private boolean matched;

    /** {@code condition} is {@code null} for CROSS JOIN. */
    public NestedLoopJoin(Operator left, Operator right, JoinType type, CompiledExpr condition) {
        this.left = left;
        this.right = right;
        this.type = type;
        this.condition = condition;
        this.columns = Joins.concat(left.columns(), right.columns());
        this.rightWidth = right.columns().size();
    }

    @Override
    public List<BoundColumn> columns() {
        return columns;
    }

    @Override
    public List<Operator> children() {
        return List.of(left, right);
    }

    @Override
    public String describe() {
        return "NestedLoopJoin(" + type + (condition == null ? "" : ", " + condition.label()) + ")";
    }

    @Override
    public void open() {
        rightRows = new ArrayList<>();
        right.open();
        try {
            Object[] row;
            while ((row = right.next()) != null) {
                rightRows.add(row);
            }
        } finally {
            right.close();
        }
        left.open();
        current = null;
    }

    @Override
    public Object[] next() {
        while (true) {
            if (current == null) {
                current = left.next();
                if (current == null) {
                    return null;
                }
                position = 0;
                matched = false;
            }
            while (position < rightRows.size()) {
                Object[] joined = Joins.combine(current, rightRows.get(position++));
                if (condition == null || Boolean.TRUE.equals(condition.evaluate(joined))) {
                    matched = true;
                    return joined;
                }
            }
            Object[] unmatched = current;
            current = null;
            if (type == JoinType.LEFT && !matched) {
                return Joins.combine(unmatched, new Object[rightWidth]);
            }
        }
    }

    @Override
    public void close() {
        rightRows = null;
        left.close();
    }
}
