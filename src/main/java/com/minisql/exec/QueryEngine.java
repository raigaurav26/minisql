package com.minisql.exec;

import com.minisql.ast.ExprWalker;
import com.minisql.ast.Explain;
import com.minisql.ast.Expr;
import com.minisql.ast.FromItem;
import com.minisql.ast.OrderItem;
import com.minisql.ast.Select;
import com.minisql.ast.SelectItem;
import com.minisql.ast.Cte;
import com.minisql.ast.CreateTable;
import com.minisql.ast.Insert;
import com.minisql.catalog.Schema;
import com.minisql.catalog.Table;
import com.minisql.catalog.Catalog;
import com.minisql.catalog.Column;
import com.minisql.optimizer.OptimizedQuery;
import com.minisql.optimizer.Optimizer;
import com.minisql.error.QueryException;
import com.minisql.parser.Parser;
import com.minisql.types.DataType;
import com.minisql.types.Values;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.UnaryOperator;

/**
 * Runs SQL against a {@link Catalog}.
 *
 * <p>The plan for a single-table query is a chain of operators, outermost first:
 * <pre>
 *   [Project(drop hidden sort columns)]
 *     [Limit(LIMIT/OFFSET)]
 *       [Sort(ORDER BY)]
 *         [Distinct]
 *           Project(select list + hidden sort columns)
 *             [Filter(HAVING)]
 *               [HashAggregate(GROUP BY keys, aggregates)]
 *                 [Filter(WHERE)]
 *               TableScan(table)
 * </pre>
 */
public final class QueryEngine {

    /** Largest LIMIT (and OFFSET) for which ORDER BY keeps only the top rows instead of sorting all. */
    static final long TOP_N_MAX = 100_000;

    private final Catalog catalog;
    private final Optimizer optimizer;

    public QueryEngine(Catalog catalog) {
        this(catalog, true);
    }

    /** @param optimize {@code false} runs queries exactly as written, for comparison and testing */
    public QueryEngine(Catalog catalog, boolean optimize) {
        this.catalog = catalog;
        this.optimizer = optimize ? new Optimizer(catalog) : null;
    }

    public QueryResult execute(String sql) {
        return switch (Parser.parse(sql)) {
            case Select select -> run(plan(select));
            case Explain explain -> explain(explain);
            case CreateTable create -> createTable(create);
            case Insert insert -> insert(insert);
        };
    }

    private QueryResult createTable(CreateTable create) {
        if (create.ifNotExists() && catalog.tableNames().contains(create.name())) {
            return status("Table " + create.name() + " already exists");
        }
        catalog.createTable(create.name(),
                create.columns().stream().map(c -> new Column(c.name(), c.type())).toList());
        return status("Created table " + create.name());
    }

    /**
     * Computes every new row first, checking each value against its column's type, and only then
     * hands them to the catalog in one call. So an error in any row leaves the table unchanged, and
     * {@code INSERT INTO t SELECT ... FROM t} reads only the rows that were there before.
     */
    private QueryResult insert(Insert insert) {
        Table table = catalog.table(insert.table());
        Schema schema = table.schema();
        int[] targets;
        if (insert.columns().isEmpty()) {
            targets = new int[schema.size()];
            for (int i = 0; i < targets.length; i++) {
                targets[i] = i;
            }
        } else {
            targets = new int[insert.columns().size()];
            for (int i = 0; i < targets.length; i++) {
                String name = insert.columns().get(i);
                targets[i] = schema.find(name).orElseThrow(() -> new QueryException(
                        "Table " + table.name() + " has no column '" + name + "' (columns: "
                                + String.join(", ", schema.columns().stream().map(Column::name).toList()) + ")"));
            }
        }

        List<Object[]> rows = new ArrayList<>();
        if (insert.query() != null) {
            QueryResult result = run(plan(insert.query()));
            if (result.columns().size() != targets.length) {
                throw new QueryException("INSERT INTO " + table.name() + " expects " + count(targets.length, "column")
                        + " but the query returns " + result.columns().size());
            }
            for (int i = 0; i < targets.length; i++) {
                Column column = schema.column(targets[i]);
                checkType(column, result.types().get(i), "the query gives " + result.types().get(i) + " for it");
            }
            for (Object[] values : result.rows()) {
                rows.add(fullRow(schema, targets, values));
            }
        } else {
            for (List<Expr> exprs : insert.values()) {
                if (exprs.size() != targets.length) {
                    throw new QueryException("INSERT INTO " + table.name() + " expects " + count(targets.length, "value")
                            + " per row but a row of VALUES has " + exprs.size());
                }
                List<SelectItem> items = exprs.stream().map(e -> new SelectItem(e, null)).toList();
                QueryResult result = run(plan(new Select(false, items, null, null, List.of(), null, List.of(), null, null)));
                for (int i = 0; i < targets.length; i++) {
                    DataType type = result.types().get(i);
                    checkType(schema.column(targets[i]), type, "the value " + exprs.get(i).toSql() + " is " + type);
                }
                rows.add(fullRow(schema, targets, result.rows().get(0)));
            }
        }
        catalog.insert(table.name(), rows);
        return status("Inserted " + count(rows.size(), "row") + " into " + table.name());
    }

    /** NULL fits any column and an INT fits a DOUBLE column; otherwise the types must match. */
    private static void checkType(Column column, DataType given, String what) {
        if (given == null || given == column.type() || (given == DataType.INT && column.type() == DataType.DOUBLE)) {
            return;
        }
        throw new QueryException("Column '" + column.name() + "' is " + column.type() + ", but " + what);
    }

    /** Places values at their target columns, NULL elsewhere, widening INT to DOUBLE where needed. */
    private static Object[] fullRow(Schema schema, int[] targets, Object[] values) {
        Object[] row = new Object[schema.size()];
        for (int i = 0; i < targets.length; i++) {
            Object v = values[i];
            if (v instanceof Long l && schema.column(targets[i]).type() == DataType.DOUBLE) {
                v = l.doubleValue();
            }
            row[targets[i]] = v;
        }
        return row;
    }

    private static String count(int n, String noun) {
        return n + " " + noun + (n == 1 ? "" : "s");
    }

    private static QueryResult status(String message) {
        return new QueryResult(List.of("result"), List.of(DataType.TEXT), List.<Object[]>of(new Object[]{message}));
    }

    /** Builds the operator tree for a SELECT without running it. */
    public Operator plan(Select select) {
        return plan(select, op -> op, Map.of());
    }

    /** A WITH query, together with the WITH queries visible where it was defined. */
    private record CteDef(Select query, Map<String, CteDef> visible) {
    }

    /** Adds a query's WITH clause to the visible queries; each one sees only those defined before it. */
    private static Map<String, CteDef> extend(Map<String, CteDef> outer, Select select) {
        if (select.with().isEmpty()) {
            return outer;
        }
        Map<String, CteDef> visible = new HashMap<>(outer);
        for (Cte cte : select.with()) {
            visible.put(cte.name(), new CteDef(cte.query(), Map.copyOf(visible)));
        }
        return Map.copyOf(visible);
    }

    /** Columns of a FROM name: a WITH query's output columns, or a catalog table's. */
    private List<Column> schemaOf(String name, Map<String, CteDef> ctes) {
        CteDef def = ctes.get(name);
        if (def == null) {
            return catalog.table(name).schema().columns();
        }
        return plan(def.query(), op -> op, def.visible()).columns().stream()
                .map(c -> new Column(c.name(), c.type() == null ? DataType.TEXT : c.type()))
                .toList();
    }

    /**
     * Plans the query as written first, which reports any error in it, then plans the optimized
     * version. That way the optimizer can never hide or change an error, only make queries faster.
     */
    private Operator plan(Select select, UnaryOperator<Operator> track, Map<String, CteDef> outer) {
        Map<String, CteDef> ctes = extend(outer, select);
        Operator asWritten = build(select, track, Map.of(), ctes);
        if (optimizer == null) {
            return asWritten;
        }
        OptimizedQuery optimized = optimizer.optimize(select, name -> schemaOf(name, ctes));
        return build(optimized.select(), track, optimized.scanColumns(), ctes);
    }

    /**
     * EXPLAIN prints the plan. EXPLAIN ANALYZE builds the plan with every operator wrapped in an
     * {@link Analyzed} counter, runs it to the end, and prints the counts next to each operator.
     */
    private QueryResult explain(Explain explain) {
        Operator root = plan(explain.query(), explain.analyze() ? Analyzed::new : op -> op, Map.of());
        if (explain.analyze()) {
            run(root);
        }
        List<Object[]> rows = PlanPrinter.lines(root).stream().map(line -> new Object[]{line}).toList();
        return new QueryResult(List.of("plan"), List.of(DataType.TEXT), rows);
    }

    /**
     * {@code track} wraps each operator as it is created; EXPLAIN ANALYZE uses it to count rows.
     * {@code scanColumns} limits the columns of each table scan (projection pruning).
     */
    private Operator build(Select select, UnaryOperator<Operator> track, Map<String, List<String>> scanColumns,
                           Map<String, CteDef> ctes) {
        // Subqueries compiled while building this plan see the same WITH queries.
        return Subqueries.withPlanner(q -> plan(q, op -> op, ctes),
                () -> buildQuery(select, track, scanColumns, ctes));
    }

    private Operator buildQuery(Select select, UnaryOperator<Operator> track, Map<String, List<String>> scanColumns,
                                Map<String, CteDef> ctes) {
        Operator root = select.from() == null ? track.apply(new SingleRow()) : scan(select.from(), track, scanColumns, ctes);

        if (select.where() != null) {
            if (ExprWalker.containsAggregate(select.where())) {
                throw new QueryException("Aggregate functions are not allowed in WHERE; use HAVING");
            }
            CompiledExpr predicate = ExprCompiler.compile(select.where(), root.scope());
            ExprCompiler.requireType(predicate.type(), DataType.BOOL, "WHERE");
            root = track.apply(new Filter(root, predicate));
        }

        boolean aggregate = AggregatePlan.isAggregateQuery(select);
        Function<Expr, CompiledExpr> compiler;
        if (aggregate) {
            AggregatePlan agg = AggregatePlan.build(select, root);
            root = track.apply(agg.operator());
            compiler = agg::compile;
            if (select.having() != null) {
                CompiledExpr having = compiler.apply(select.having());
                ExprCompiler.requireType(having.type(), DataType.BOOL, "HAVING");
                root = track.apply(new Filter(root, having));
            }
        } else {
            Scope input = root.scope();
            compiler = e -> ExprCompiler.compile(e, input);
        }

        // Select list. itemExprs keeps the AST behind each output column, for ORDER BY matching.
        Scope scope = root.scope();
        List<CompiledExpr> exprs = new ArrayList<>();
        List<BoundColumn> columns = new ArrayList<>();
        List<Expr> itemExprs = new ArrayList<>();
        for (SelectItem item : select.items()) {
            if (item.expr() instanceof Expr.Star star) {
                if (aggregate) {
                    throw new QueryException("SELECT * cannot be used with GROUP BY or aggregate functions");
                }
                for (int i : scope.expandStar(star)) {
                    BoundColumn c = scope.columns().get(i);
                    exprs.add(new CompiledExpr(row -> row[i], c.type()));
                    columns.add(c);
                    itemExprs.add(new Expr.ColumnRef(c.table(), c.name()));
                }
            } else {
                CompiledExpr e = compiler.apply(item.expr());
                exprs.add(e);
                columns.add(new BoundColumn(null, outputName(item), e.type()));
                itemExprs.add(item.expr());
            }
        }
        int visible = exprs.size();

        // ORDER BY keys that are not output columns are computed as hidden extra columns
        // and removed again after sorting.
        List<Sort.Key> keys = new ArrayList<>();
        for (OrderItem order : select.orderBy()) {
            int index = outputIndex(order.expr(), columns, itemExprs, visible);
            if (index < 0) {
                if (select.distinct()) {
                    throw new QueryException("With SELECT DISTINCT, ORDER BY expressions must appear in the select list: "
                            + order.expr().toSql());
                }
                CompiledExpr e = compiler.apply(order.expr());
                exprs.add(e);
                columns.add(new BoundColumn(null, order.expr().toSql(), e.type()));
                index = exprs.size() - 1;
            }
            keys.add(new Sort.Key(index, order.descending()));
        }

        root = track.apply(new Project(root, exprs, columns));
        if (select.distinct()) {
            root = track.apply(new Distinct(root));
        }
        long limit = select.limit() == null ? Limit.NONE : constantCount(select.limit(), "LIMIT");
        long offset = select.offset() == null ? 0 : constantCount(select.offset(), "OFFSET");
        if (!keys.isEmpty()) {
            // ORDER BY ... LIMIT n only needs the first n + offset rows: keep those in a heap
            boolean topN = limit != Limit.NONE && limit <= TOP_N_MAX && offset <= TOP_N_MAX;
            root = track.apply(new Sort(root, keys, topN ? limit + offset : Sort.NO_TOP));
        }
        if (select.limit() != null || select.offset() != null) {
            root = track.apply(new Limit(root, limit, offset));
        }
        if (exprs.size() > visible) {
            List<CompiledExpr> keep = new ArrayList<>();
            for (int i = 0; i < visible; i++) {
                int pos = i;
                keep.add(new CompiledExpr(row -> row[pos], columns.get(i).type()));
            }
            root = track.apply(new Project(root, keep, columns.subList(0, visible)));
        }
        return root;
    }

    /**
     * Output column an ORDER BY key refers to, or -1 if it must be computed from the input.
     * A key matches by position ({@code ORDER BY 2}), by output name or alias, or by being the
     * same expression as a select item.
     */
    private static int outputIndex(Expr key, List<BoundColumn> columns, List<Expr> itemExprs, int visible) {
        if (key instanceof Expr.Literal lit && lit.value() instanceof Long n) {
            if (n < 1 || n > visible) {
                throw new QueryException("ORDER BY position " + n + " is not in the select list (1 to " + visible + ")");
            }
            return (int) (n - 1);
        }
        if (key instanceof Expr.ColumnRef ref && ref.table() == null) {
            List<Integer> matches = new ArrayList<>();
            for (int i = 0; i < visible; i++) {
                if (columns.get(i).name().equals(ref.name())) {
                    matches.add(i);
                }
            }
            if (!matches.isEmpty()
                    && matches.stream().allMatch(i -> itemExprs.get(i).equals(itemExprs.get(matches.get(0))))) {
                return matches.get(0);
            }
        }
        for (int i = 0; i < visible; i++) {
            if (itemExprs.get(i).equals(key)) {
                return i;
            }
        }
        return -1;
    }

    /** LIMIT and OFFSET take a constant, non-negative integer such as {@code 10} or {@code 5 * 2}. */
    private static long constantCount(Expr expr, String clause) {
        CompiledExpr c;
        try {
            c = ExprCompiler.compile(expr, new Scope(List.of()));
        } catch (QueryException e) {
            throw new QueryException(clause + " must be a constant: " + e.getMessage());
        }
        Object v = c.evaluate(new Object[0]);
        if (!(v instanceof Long n)) {
            throw new QueryException(clause + " must be an integer but got " + (v == null ? "NULL" : Values.typeOf(v)));
        }
        if (n < 0) {
            throw new QueryException(clause + " must not be negative");
        }
        return n;
    }

    private Operator scan(FromItem from, UnaryOperator<Operator> track, Map<String, List<String>> scanColumns,
                          Map<String, CteDef> ctes) {
        Joins.checkUniqueNames(from);
        return source(from, track, scanColumns, ctes);
    }

    private Operator source(FromItem from, UnaryOperator<Operator> track, Map<String, List<String>> scanColumns,
                            Map<String, CteDef> ctes) {
        return track.apply(switch (from) {
            case FromItem.TableRef ref -> {
                CteDef cte = ctes.get(ref.name());
                yield cte != null
                        ? new CteScan(plan(cte.query(), track, cte.visible()), ref.name(), ref.visibleName())
                        : new TableScan(catalog.table(ref.name()), ref.visibleName(), scanColumns.get(ref.visibleName()));
            }
            case FromItem.Join join -> Joins.plan(source(join.left(), track, scanColumns, ctes),
                    source(join.right(), track, scanColumns, ctes), join);
            case FromItem.Filtered f -> {
                Operator input = source(f.source(), track, scanColumns, ctes);
                CompiledExpr condition = ExprCompiler.compile(f.condition(), input.scope());
                ExprCompiler.requireType(condition.type(), DataType.BOOL, "WHERE");
                yield new Filter(input, condition);
            }
        });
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
