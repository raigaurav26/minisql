package com.minisql.ast;

import java.util.Objects;

/**
 * {@code EXPLAIN query} prints the plan without running it. {@code EXPLAIN ANALYZE query} runs the
 * query and adds the number of rows and the time spent in each operator.
 */
public record Explain(Select query, boolean analyze) implements Statement {
    public Explain {
        Objects.requireNonNull(query, "query");
    }

    @Override
    public String toSql() {
        return (analyze ? "EXPLAIN ANALYZE " : "EXPLAIN ") + query.toSql();
    }
}
