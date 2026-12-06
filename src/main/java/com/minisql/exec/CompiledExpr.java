package com.minisql.exec;

import com.minisql.types.DataType;

/**
 * An expression with its column references already resolved to row positions, ready to run
 * once per row.
 *
 * @param eval computes the value for one row ({@code null} is SQL NULL)
 * @param type the static result type, or {@code null} if unknown (a bare {@code NULL})
 */
public record CompiledExpr(Eval eval, DataType type) {

    @FunctionalInterface
    public interface Eval {
        Object apply(Object[] row);
    }

    public Object evaluate(Object[] row) {
        return eval.apply(row);
    }
}
