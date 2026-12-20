package com.minisql.exec;

import com.minisql.ast.Expr;
import com.minisql.ast.ExprWalker;
import com.minisql.ast.FromItem;
import com.minisql.ast.OrderItem;
import com.minisql.ast.Select;
import com.minisql.ast.SelectItem;
import com.minisql.error.QueryException;
import com.minisql.types.DataType;
import com.minisql.types.Values;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Uncorrelated subqueries: scalar {@code (SELECT ...)}, {@code x IN (SELECT ...)} and
 * {@code EXISTS (SELECT ...)}.
 *
 * <p>The subquery is planned when the outer expression is compiled, so its errors are reported
 * up front, and it runs lazily the first time a row needs its value; after that the result is
 * reused for every row. A subquery that refers to a column of the outer query (a correlated
 * subquery) is reported as not supported.
 *
 * <p>The query engine installs the planner for the duration of planning one query, so the
 * subquery sees the same WITH queries as the query around it.
 */
final class Subqueries {

    private static final ThreadLocal<Function<Select, Operator>> PLANNER = new ThreadLocal<>();

    private Subqueries() {
    }

    /** Runs {@code body} with {@code planner} available to subqueries compiled inside it. */
    static <T> T withPlanner(Function<Select, Operator> planner, Supplier<T> body) {
        Function<Select, Operator> previous = PLANNER.get();
        PLANNER.set(planner);
        try {
            return body.get();
        } finally {
            if (previous == null) {
                PLANNER.remove();
            } else {
                PLANNER.set(previous);
            }
        }
    }

    static CompiledExpr scalar(Expr.ScalarSubquery sub, Scope outer) {
        Operator plan = plan(sub.query(), outer);
        oneColumn(plan, "used as a value");
        Lazy<Object> value = new Lazy<>(() -> {
            plan.open();
            try {
                Object[] first = plan.next();
                if (first != null && plan.next() != null) {
                    throw new QueryException("A subquery used as a value returned more than one row");
                }
                return first == null ? null : first[0];
            } finally {
                plan.close();
            }
        });
        return new CompiledExpr(row -> value.get(), plan.columns().get(0).type());
    }

    static CompiledExpr exists(Expr.Exists sub, Scope outer) {
        Operator plan = plan(sub.query(), outer);
        Lazy<Boolean> any = new Lazy<>(() -> {
            plan.open();
            try {
                return plan.next() != null;
            } finally {
                plan.close();
            }
        });
        return new CompiledExpr(row -> any.get(), DataType.BOOL);
    }

    /**
     * Same rules as an IN list: a match is TRUE; no match is FALSE, or NULL if the subquery
     * returned a NULL; a NULL operand gives NULL. One extra case: IN over an empty result is
     * FALSE (NOT IN is TRUE) even for a NULL operand, because there is nothing it could equal.
     */
    static CompiledExpr in(Expr.InSubquery in, Scope outer) {
        CompiledExpr operand = ExprCompiler.compile(in.operand(), outer);
        Operator plan = plan(in.query(), outer);
        oneColumn(plan, "after IN");
        DataType valueType = plan.columns().get(0).type();
        ExprCompiler.checkComparable(operand.type(), valueType, "IN");
        boolean hashable = operand.type() != null && operand.type() == valueType;
        boolean negated = in.negated();
        Lazy<ValueSet> set = new Lazy<>(() -> ValueSet.read(plan, hashable));
        return new CompiledExpr(row -> {
            ValueSet values = set.get();
            if (values.isEmpty()) {
                return negated;
            }
            Object x = operand.evaluate(row);
            if (x == null) {
                return null;
            }
            if (values.contains(x)) {
                return !negated;
            }
            return values.sawNull ? null : negated;
        }, DataType.BOOL);
    }

    // ------------------------------------------------------------------ helpers

    private static Operator plan(Select query, Scope outer) {
        Function<Select, Operator> planner = PLANNER.get();
        if (planner == null) {
            throw new QueryException("Subqueries can only be used in a query run by the query engine");
        }
        try {
            return planner.apply(query);
        } catch (QueryException e) {
            for (Expr.ColumnRef ref : columnRefs(query)) {
                boolean namesIt = e.getMessage().equals("Unknown column '" + ref.toSql() + "'")
                        || (ref.table() != null && e.getMessage().equals("Unknown table or alias '" + ref.table() + "'"));
                if (namesIt && resolves(outer, ref)) {
                    throw new QueryException("Correlated subqueries are not supported yet: the subquery uses "
                            + ref.toSql() + " from the outer query");
                }
            }
            throw e;
        }
    }

    private static boolean resolves(Scope scope, Expr.ColumnRef ref) {
        try {
            scope.resolve(ref);
            return true;
        } catch (QueryException e) {
            return false;
        }
    }

    private static void oneColumn(Operator plan, String where) {
        int n = plan.columns().size();
        if (n != 1) {
            throw new QueryException("A subquery " + where + " must return one column, but this one returns " + n);
        }
    }

    /** Column references in the top level of a query (not inside its own subqueries). */
    private static List<Expr.ColumnRef> columnRefs(Select s) {
        List<Expr> exprs = new ArrayList<>();
        for (SelectItem i : s.items()) {
            exprs.add(i.expr());
        }
        exprs.addAll(s.groupBy());
        for (OrderItem o : s.orderBy()) {
            exprs.add(o.expr());
        }
        if (s.where() != null) {
            exprs.add(s.where());
        }
        if (s.having() != null) {
            exprs.add(s.having());
        }
        if (s.from() != null) {
            conditions(s.from(), exprs);
        }
        List<Expr.ColumnRef> refs = new ArrayList<>();
        for (Expr e : exprs) {
            ExprWalker.forEach(e, x -> {
                if (x instanceof Expr.ColumnRef ref) {
                    refs.add(ref);
                }
            });
        }
        return refs;
    }

    private static void conditions(FromItem f, List<Expr> out) {
        switch (f) {
            case FromItem.TableRef t -> { }
            case FromItem.Join j -> {
                if (j.condition() != null) {
                    out.add(j.condition());
                }
                conditions(j.left(), out);
                conditions(j.right(), out);
            }
            case FromItem.Filtered x -> {
                out.add(x.condition());
                conditions(x.source(), out);
            }
        }
    }

    /** Computes a value on first use and keeps it. */
    private static final class Lazy<T> {
        private final Supplier<T> compute;
        private boolean done;
        private T value;

        Lazy(Supplier<T> compute) {
            this.compute = compute;
        }

        T get() {
            if (!done) {
                value = compute.get();
                done = true;
            }
            return value;
        }
    }

    /** The values a subquery returned, hashed when the types allow exact lookups. */
    private static final class ValueSet {
        final Set<RowKey> hashed;
        final List<Object> list = new ArrayList<>();
        boolean sawNull;
        int size;

        private ValueSet(boolean hashable) {
            hashed = hashable ? new HashSet<>() : null;
        }

        static ValueSet read(Operator plan, boolean hashable) {
            ValueSet set = new ValueSet(hashable);
            plan.open();
            try {
                Object[] row;
                while ((row = plan.next()) != null) {
                    set.size++;
                    Object v = row[0];
                    if (v == null) {
                        set.sawNull = true;
                    } else if (set.hashed != null) {
                        set.hashed.add(RowKey.of(new Object[]{v}));
                    } else {
                        set.list.add(v);
                    }
                }
            } finally {
                plan.close();
            }
            return set;
        }

        boolean isEmpty() {
            return size == 0;
        }

        boolean contains(Object x) {
            if (hashed != null) {
                return hashed.contains(RowKey.of(new Object[]{x}));
            }
            for (Object v : list) {
                if (Values.equal(x, v)) {
                    return true;
                }
            }
            return false;
        }
    }
}
