package com.minisql.exec;

import java.util.List;

/**
 * A Volcano-style iterator: the root asks its child for one row at a time, so rows stream
 * through the plan instead of being copied into intermediate lists.
 *
 * <p>Life cycle: {@link #open()}, then {@link #next()} until it returns {@code null}, then
 * {@link #close()}.
 */
public interface Operator extends AutoCloseable {

    /** Columns of the rows this operator produces. */
    List<BoundColumn> columns();

    void open();

    /** The next row, or {@code null} when there are no more. */
    Object[] next();

    @Override
    void close();

    /** Inputs of this operator, for printing and inspecting plans. */
    default List<Operator> children() {
        return List.of();
    }

    /** One-line description of this operator, such as {@code Filter} or {@code HashJoin(INNER, 1 key)}. */
    default String describe() {
        return getClass().getSimpleName();
    }

    default Scope scope() {
        return new Scope(columns());
    }
}
