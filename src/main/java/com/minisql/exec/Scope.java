package com.minisql.exec;

import com.minisql.ast.Expr;
import com.minisql.error.QueryException;

import java.util.ArrayList;
import java.util.List;

/** The columns of an operator's rows, used to turn column names into row positions. */
public record Scope(List<BoundColumn> columns) {

    public Scope {
        columns = List.copyOf(columns);
    }

    /** Position of a column reference, or a clear error if it is unknown or ambiguous. */
    public int resolve(Expr.ColumnRef ref) {
        if (ref.table() != null && columns.stream().noneMatch(c -> ref.table().equals(c.table()))) {
            throw new QueryException("Unknown table or alias '" + ref.table() + "'");
        }
        List<Integer> matches = new ArrayList<>();
        for (int i = 0; i < columns.size(); i++) {
            BoundColumn c = columns.get(i);
            if (c.name().equals(ref.name()) && (ref.table() == null || ref.table().equals(c.table()))) {
                matches.add(i);
            }
        }
        if (matches.isEmpty()) {
            throw new QueryException("Unknown column '" + ref.toSql() + "'");
        }
        if (matches.size() > 1) {
            throw new QueryException("Column '" + ref.name() + "' is ambiguous; qualify it with a table name");
        }
        return matches.get(0);
    }

    /** Positions of the columns that {@code *} or {@code t.*} stands for. */
    public List<Integer> expandStar(Expr.Star star) {
        List<Integer> result = new ArrayList<>();
        for (int i = 0; i < columns.size(); i++) {
            if (star.table() == null || star.table().equals(columns.get(i).table())) {
                result.add(i);
            }
        }
        if (result.isEmpty()) {
            throw new QueryException(star.table() == null
                    ? "SELECT * needs a FROM clause" : "Unknown table or alias '" + star.table() + "'");
        }
        return result;
    }
}
