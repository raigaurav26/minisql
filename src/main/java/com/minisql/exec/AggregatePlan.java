package com.minisql.exec;

import com.minisql.ast.ExprWalker;
import com.minisql.ast.Expr;
import com.minisql.ast.OrderItem;
import com.minisql.ast.Select;
import com.minisql.ast.SelectItem;
import com.minisql.error.QueryException;

import java.util.ArrayList;
import java.util.List;

/**
 * Plans the aggregation step of a GROUP BY or aggregate query.
 *
 * <p>The {@link HashAggregate} operator outputs the group keys followed by the aggregate results.
 * Expressions above it (select list, HAVING, ORDER BY) are rewritten so that each group key and
 * each aggregate call becomes a reference to one of those output columns. Any other column
 * reference left over is an error: it would have a different value in each row of the group.
 */
final class AggregatePlan {

    /** Prefix for internal column names; NUL cannot appear in a column the user can name usefully. */
    private static final String KEY = "\0key";
    private static final String AGG = "\0agg";

    private final Scope input;
    private final List<Expr> keys;
    private final int[] keyColumn;
    private final List<Expr.FunctionCall> calls;
    private final HashAggregate operator;

    private AggregatePlan(Select select, Operator child) {
        this.input = child.scope();
        this.keys = groupKeys(select);
        this.keyColumn = new int[keys.size()];
        List<CompiledExpr> compiledKeys = new ArrayList<>();
        List<BoundColumn> columns = new ArrayList<>();
        for (int i = 0; i < keys.size(); i++) {
            Expr key = keys.get(i);
            if (ExprWalker.containsAggregate(key)) {
                throw new QueryException("Aggregate functions are not allowed in GROUP BY: " + key.toSql());
            }
            CompiledExpr c = ExprCompiler.compile(key, input);
            compiledKeys.add(c);
            keyColumn[i] = key instanceof Expr.ColumnRef ref ? input.resolve(ref) : -1;
            columns.add(new BoundColumn(null, KEY + i, c.type()));
        }

        this.calls = new ArrayList<>();
        for (SelectItem item : select.items()) {
            ExprWalker.collectAggregates(item.expr(), calls);
        }
        if (select.having() != null) {
            ExprWalker.collectAggregates(select.having(), calls);
        }
        for (OrderItem order : select.orderBy()) {
            ExprWalker.collectAggregates(order.expr(), calls);
        }
        List<Aggregates.Spec> specs = new ArrayList<>();
        for (int i = 0; i < calls.size(); i++) {
            Aggregates.Spec spec = Aggregates.compile(calls.get(i), input);
            specs.add(spec);
            columns.add(new BoundColumn(null, AGG + i, spec.type()));
        }
        this.operator = new HashAggregate(child, compiledKeys, specs, columns,
                calls.stream().map(Expr::toSql).toList());
    }

    static AggregatePlan build(Select select, Operator child) {
        return new AggregatePlan(select, child);
    }

    static boolean isAggregateQuery(Select s) {
        return !s.groupBy().isEmpty() || s.having() != null
                || s.items().stream().anyMatch(i -> ExprWalker.containsAggregate(i.expr()))
                || s.orderBy().stream().anyMatch(o -> ExprWalker.containsAggregate(o.expr()));
    }

    Operator operator() {
        return operator;
    }

    /** Compiles an expression that is evaluated once per group. */
    CompiledExpr compile(Expr expr) {
        return ExprCompiler.compile(ExprWalker.rewrite(expr, this::replace), operator.scope())
                .withSql(ExprCompiler.display(expr));
    }

    private Expr replace(Expr e) {
        if (ExprWalker.isAggregate(e)) {
            return new Expr.ColumnRef(AGG + calls.indexOf(e));
        }
        for (int i = 0; i < keys.size(); i++) {
            if (keys.get(i).equals(e)) {
                return new Expr.ColumnRef(KEY + i);
            }
        }
        if (e instanceof Expr.ColumnRef ref) {
            int column = input.resolve(ref); // reports unknown or ambiguous names first
            for (int i = 0; i < keys.size(); i++) {
                if (keyColumn[i] == column) {
                    return new Expr.ColumnRef(KEY + i);
                }
            }
            throw new QueryException("Column '" + ref.toSql()
                    + "' must appear in GROUP BY or be used in an aggregate function");
        }
        return null;
    }

    /** GROUP BY expressions; a number such as {@code GROUP BY 1} means that select item. */
    private static List<Expr> groupKeys(Select select) {
        List<Expr> keys = new ArrayList<>();
        for (Expr g : select.groupBy()) {
            if (g instanceof Expr.Literal lit && lit.value() instanceof Long n) {
                if (n < 1 || n > select.items().size()) {
                    throw new QueryException("GROUP BY position " + n + " is not in the select list (1 to "
                            + select.items().size() + ")");
                }
                Expr item = select.items().get((int) (n - 1)).expr();
                if (item instanceof Expr.Star) {
                    throw new QueryException("GROUP BY position " + n + " refers to *");
                }
                g = item;
            }
            keys.add(g);
        }
        return keys;
    }
}
