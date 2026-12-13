package com.minisql.exec;

import com.minisql.ast.FromItem.JoinType;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Equi-join in O(left + right): builds a hash table on the right input's join keys, then streams
 * the left input and looks each row up. Rows whose key contains NULL never match, because
 * {@code NULL = NULL} is not true in SQL. Any non-equality part of the ON condition is checked
 * as a residual on each candidate pair. Output keeps left-row order, and for each left row the
 * right rows' input order.
 */
public final class HashJoin implements Operator {

    private final Operator left;
    private final Operator right;
    private final JoinType type;
    private final List<CompiledExpr> leftKeys;
    private final List<CompiledExpr> rightKeys;
    private final CompiledExpr residual;
    private final List<BoundColumn> columns;
    private final int rightWidth;

    private Map<RowKey, List<Object[]>> table;
    private Object[] current;
    private List<Object[]> candidates;
    private int position;
    private boolean matched;

    /**
     * @param leftKeys  key expressions over left rows
     * @param rightKeys key expressions over right rows, pairwise equal in type to {@code leftKeys}
     * @param residual  extra condition over joined rows, or {@code null}
     */
    public HashJoin(Operator left, Operator right, JoinType type,
                    List<CompiledExpr> leftKeys, List<CompiledExpr> rightKeys, CompiledExpr residual) {
        if (type == JoinType.CROSS || leftKeys.isEmpty() || leftKeys.size() != rightKeys.size()) {
            throw new IllegalArgumentException("HashJoin needs INNER or LEFT and matching key lists");
        }
        this.left = left;
        this.right = right;
        this.type = type;
        this.leftKeys = List.copyOf(leftKeys);
        this.rightKeys = List.copyOf(rightKeys);
        this.residual = residual;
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
        StringBuilder sb = new StringBuilder("HashJoin(").append(type).append(", ");
        for (int i = 0; i < leftKeys.size(); i++) {
            sb.append(i == 0 ? "" : " AND ").append(leftKeys.get(i).label()).append(" = ").append(rightKeys.get(i).label());
        }
        if (residual != null) {
            sb.append(", residual: ").append(residual.label());
        }
        return sb.append(')').toString();
    }

    @Override
    public void open() {
        table = new HashMap<>();
        right.open();
        try {
            Object[] row;
            while ((row = right.next()) != null) {
                RowKey key = key(rightKeys, row);
                if (key != null) {
                    table.computeIfAbsent(key, k -> new ArrayList<>()).add(row);
                }
            }
        } finally {
            right.close();
        }
        left.open();
        current = null;
    }

    /** Key values of a row, or {@code null} if any is NULL. */
    private static RowKey key(List<CompiledExpr> exprs, Object[] row) {
        Object[] values = new Object[exprs.size()];
        for (int i = 0; i < values.length; i++) {
            values[i] = exprs.get(i).evaluate(row);
            if (values[i] == null) {
                return null;
            }
        }
        return RowKey.of(values);
    }

    @Override
    public Object[] next() {
        while (true) {
            if (current == null) {
                current = left.next();
                if (current == null) {
                    return null;
                }
                RowKey key = key(leftKeys, current);
                candidates = key == null ? List.of() : table.getOrDefault(key, List.of());
                position = 0;
                matched = false;
            }
            while (position < candidates.size()) {
                Object[] joined = Joins.combine(current, candidates.get(position++));
                if (residual == null || Boolean.TRUE.equals(residual.evaluate(joined))) {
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
        table = null;
        left.close();
    }
}
