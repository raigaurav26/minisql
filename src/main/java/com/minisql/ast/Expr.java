package com.minisql.ast;

import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;

/** A SQL expression. Every node can print itself back to SQL with {@link #toSql()}. */
public sealed interface Expr {

    /** SQL text for this expression. Compound expressions are fully parenthesised. */
    String toSql();

    /** A constant: {@code null} (SQL NULL), {@link Long}, {@link BigDecimal}, {@link String} or {@link Boolean}. */
    record Literal(Object value) implements Expr {
        public Literal {
            if (value != null && !(value instanceof Long || value instanceof BigDecimal
                    || value instanceof String || value instanceof Boolean)) {
                throw new IllegalArgumentException("Unsupported literal type: " + value.getClass().getName());
            }
        }

        public static final Literal NULL = new Literal(null);

        @Override
        public String toSql() {
            if (value == null) {
                return "NULL";
            }
            if (value instanceof String s) {
                return "'" + s.replace("'", "''") + "'";
            }
            if (value instanceof Boolean b) {
                return b ? "TRUE" : "FALSE";
            }
            if (value instanceof BigDecimal d) {
                return d.toString();
            }
            return value.toString();
        }
    }

    /** A column, optionally qualified by a table name or alias: {@code name} or {@code u.name}. */
    record ColumnRef(String table, String name) implements Expr {
        public ColumnRef {
            Objects.requireNonNull(name, "name");
        }

        public ColumnRef(String name) {
            this(null, name);
        }

        @Override
        public String toSql() {
            return table == null ? Names.quote(name) : Names.quote(table) + "." + Names.quote(name);
        }
    }

    /** {@code *} or {@code t.*}. Only valid in a select list or as {@code COUNT(*)}. */
    record Star(String table) implements Expr {
        @Override
        public String toSql() {
            return table == null ? "*" : Names.quote(table) + ".*";
        }
    }

    /** {@code -x}, {@code +x} or {@code NOT x}. */
    record Unary(UnaryOp op, Expr operand) implements Expr {
        public Unary {
            Objects.requireNonNull(op, "op");
            Objects.requireNonNull(operand, "operand");
        }

        @Override
        public String toSql() {
            return op == UnaryOp.NOT
                    ? "(NOT " + operand.toSql() + ")"
                    : "(" + op.symbol() + operand.toSql() + ")";
        }
    }

    /** Arithmetic, comparison, logical or concatenation operator with two operands. */
    record Binary(BinaryOp op, Expr left, Expr right) implements Expr {
        public Binary {
            Objects.requireNonNull(op, "op");
            Objects.requireNonNull(left, "left");
            Objects.requireNonNull(right, "right");
        }

        @Override
        public String toSql() {
            return "(" + left.toSql() + " " + op.symbol() + " " + right.toSql() + ")";
        }
    }

    /** {@code x IS [NOT] NULL}. */
    record IsNull(Expr operand, boolean negated) implements Expr {
        @Override
        public String toSql() {
            return "(" + operand.toSql() + (negated ? " IS NOT NULL)" : " IS NULL)");
        }
    }

    /** {@code x [NOT] IN (a, b, c)}. */
    record InList(Expr operand, List<Expr> values, boolean negated) implements Expr {
        public InList {
            values = List.copyOf(values);
            if (values.isEmpty()) {
                throw new IllegalArgumentException("IN list must not be empty");
            }
        }

        @Override
        public String toSql() {
            return "(" + operand.toSql() + (negated ? " NOT IN (" : " IN (") + Names.join(values) + "))";
        }
    }

    /** {@code x [NOT] BETWEEN low AND high}. */
    record Between(Expr operand, Expr low, Expr high, boolean negated) implements Expr {
        @Override
        public String toSql() {
            return "(" + operand.toSql() + (negated ? " NOT BETWEEN " : " BETWEEN ")
                    + low.toSql() + " AND " + high.toSql() + ")";
        }
    }

    /** {@code x [NOT] LIKE pattern}. */
    record Like(Expr operand, Expr pattern, boolean negated) implements Expr {
        @Override
        public String toSql() {
            return "(" + operand.toSql() + (negated ? " NOT LIKE " : " LIKE ") + pattern.toSql() + ")";
        }
    }

    /** A function call such as {@code UPPER(name)}, {@code COUNT(*)} or {@code COUNT(DISTINCT city)}. */
    record FunctionCall(String name, List<Expr> args, boolean distinct) implements Expr {
        public FunctionCall {
            Objects.requireNonNull(name, "name");
            args = List.copyOf(args);
        }

        /** True for {@code COUNT(*)}. */
        public boolean isCountStar() {
            return name.equals("count") && args.size() == 1 && args.get(0) instanceof Star s && s.table() == null;
        }

        @Override
        public String toSql() {
            return name.toUpperCase(java.util.Locale.ROOT) + "(" + (distinct ? "DISTINCT " : "") + Names.join(args) + ")";
        }
    }

    /**
     * {@code CASE [operand] WHEN ... THEN ... [ELSE ...] END}. With an operand it is a "simple" CASE
     * that compares the operand with each WHEN value; without one each WHEN is a condition.
     */
    record Case(Expr operand, List<When> whens, Expr elseResult) implements Expr {
        public Case {
            whens = List.copyOf(whens);
            if (whens.isEmpty()) {
                throw new IllegalArgumentException("CASE needs at least one WHEN");
            }
        }

        @Override
        public String toSql() {
            StringBuilder sb = new StringBuilder("(CASE");
            if (operand != null) {
                sb.append(' ').append(operand.toSql());
            }
            for (When w : whens) {
                sb.append(" WHEN ").append(w.condition().toSql()).append(" THEN ").append(w.result().toSql());
            }
            if (elseResult != null) {
                sb.append(" ELSE ").append(elseResult.toSql());
            }
            return sb.append(" END)").toString();
        }
    }

    /**
     * A subquery used as a value: {@code (SELECT MAX(age) FROM customers)}. It must return one
     * column; no rows gives NULL and more than one row is an error.
     */
    record ScalarSubquery(Select query) implements Expr {
        public ScalarSubquery {
            Objects.requireNonNull(query, "query");
        }

        @Override
        public String toSql() {
            return "(" + query.toSql() + ")";
        }
    }

    /** {@code x [NOT] IN (SELECT ...)}, with the same NULL rules as an IN list. */
    record InSubquery(Expr operand, Select query, boolean negated) implements Expr {
        public InSubquery {
            Objects.requireNonNull(operand, "operand");
            Objects.requireNonNull(query, "query");
        }

        @Override
        public String toSql() {
            return "(" + operand.toSql() + (negated ? " NOT IN (" : " IN (") + query.toSql() + "))";
        }
    }

    /** {@code EXISTS (SELECT ...)}: TRUE if the subquery returns at least one row. Never NULL. */
    record Exists(Select query) implements Expr {
        public Exists {
            Objects.requireNonNull(query, "query");
        }

        @Override
        public String toSql() {
            return "(EXISTS (" + query.toSql() + "))";
        }
    }

    /** One {@code WHEN condition THEN result} branch of a {@link Case}. */
    record When(Expr condition, Expr result) {
        public When {
            Objects.requireNonNull(condition, "condition");
            Objects.requireNonNull(result, "result");
        }
    }
}
