package com.minisql.exec;

import com.minisql.ast.Expr;
import com.minisql.ast.FromItem;
import com.minisql.ast.Select;
import com.minisql.ast.SelectItem;
import com.minisql.ast.Statement;
import com.minisql.catalog.Catalog;
import com.minisql.error.QueryException;
import com.minisql.parser.Parser;
import com.minisql.types.DataType;

import java.util.ArrayList;
import java.util.List;

/**
 * Runs SQL against a {@link Catalog}.
 *
 * <p>The plan for a single-table query is a chain of operators:
 * <pre>
 *   Project(select list)
 *     Filter(WHERE)
 *       TableScan(table)
 * </pre>
 */
public final class QueryEngine {

    private final Catalog catalog;

    public QueryEngine(Catalog catalog) {
        this.catalog = catalog;
    }

    public QueryResult execute(String sql) {
        Statement statement = Parser.parse(sql);
        return run(plan((Select) statement));
    }

    /** Builds the operator tree for a SELECT without running it. */
    public Operator plan(Select select) {
        rejectUnsupported(select);
        Operator root = select.from() == null ? new SingleRow() : scan(select.from());

        if (select.where() != null) {
            CompiledExpr predicate = ExprCompiler.compile(select.where(), root.scope());
            ExprCompiler.requireType(predicate.type(), DataType.BOOL, "WHERE");
            root = new Filter(root, predicate);
        }

        Scope scope = root.scope();
        List<CompiledExpr> exprs = new ArrayList<>();
        List<BoundColumn> columns = new ArrayList<>();
        for (SelectItem item : select.items()) {
            if (item.expr() instanceof Expr.Star star) {
                for (int i : scope.expandStar(star)) {
                    BoundColumn c = scope.columns().get(i);
                    exprs.add(new CompiledExpr(row -> row[i], c.type()));
                    columns.add(c);
                }
            } else {
                CompiledExpr e = ExprCompiler.compile(item.expr(), scope);
                exprs.add(e);
                columns.add(new BoundColumn(null, outputName(item), e.type()));
            }
        }
        return new Project(root, exprs, columns);
    }

    private Operator scan(FromItem from) {
        if (from instanceof FromItem.TableRef ref) {
            return new TableScan(catalog.table(ref.name()), ref.visibleName());
        }
        throw new QueryException("JOIN is not supported yet");
    }

    private static void rejectUnsupported(Select s) {
        if (s.distinct()) {
            throw ExprCompiler.notYet("SELECT DISTINCT");
        }
        if (!s.groupBy().isEmpty() || s.having() != null) {
            throw ExprCompiler.notYet("GROUP BY");
        }
        if (!s.orderBy().isEmpty()) {
            throw ExprCompiler.notYet("ORDER BY");
        }
        if (s.limit() != null || s.offset() != null) {
            throw ExprCompiler.notYet("LIMIT/OFFSET");
        }
    }

    /** The alias if given, the column name for a plain column, else the expression's SQL. */
    private static String outputName(SelectItem item) {
        if (item.alias() != null) {
            return item.alias();
        }
        if (item.expr() instanceof Expr.ColumnRef ref) {
            return ref.name();
        }
        return item.expr().toSql();
    }

    private static QueryResult run(Operator root) {
        List<Object[]> rows = new ArrayList<>();
        root.open();
        try {
            Object[] row;
            while ((row = root.next()) != null) {
                rows.add(row);
            }
        } finally {
            root.close();
        }
        List<String> names = root.columns().stream().map(BoundColumn::name).toList();
        List<DataType> types = root.columns().stream().map(BoundColumn::type).toList();
        return new QueryResult(names, types, rows);
    }
}
