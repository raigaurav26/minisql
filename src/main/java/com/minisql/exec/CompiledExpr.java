package com.minisql.exec;

import com.minisql.types.DataType;

/**
 * An expression with its column references already resolved to row positions, ready to run
 * once per row.
 *
 * @param eval computes the value for one row ({@code null} is SQL NULL)
 * @param type the static result type, or {@code null} if unknown (a bare {@code NULL})
 * @param sql  the source expression as SQL, for EXPLAIN output; {@code null} for internal expressions
 */
public record CompiledExpr(Eval eval, DataType type, String sql) {

    public CompiledExpr(Eval eval, DataType type) {
        this(eval, type, null);
    }

    public CompiledExpr withSql(String text) {
        return new CompiledExpr(eval, type, text);
    }

    /** The SQL text, or a placeholder for internal expressions. */
    public String label() {
        return sql != null ? sql : "?";
    }

    @FunctionalInterface
    public interface Eval {
        Object apply(Object[] row);
    }

    public Object evaluate(Object[] row) {
        return eval.apply(row);
    }
}
