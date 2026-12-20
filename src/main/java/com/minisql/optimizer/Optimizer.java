package com.minisql.optimizer;

import com.minisql.ast.BinaryOp;
import com.minisql.ast.Expr;
import com.minisql.ast.ExprWalker;
import com.minisql.ast.FromItem;
import com.minisql.ast.FromItem.JoinType;
import com.minisql.ast.OrderItem;
import com.minisql.ast.Select;
import com.minisql.ast.SelectItem;
import com.minisql.catalog.Catalog;
import com.minisql.catalog.Column;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Rule-based query optimizer. It rewrites a SELECT that has already been checked by planning it
 * once, so the rules only have to preserve results, not error reporting. Rules, in order:
 *
 * <ol>
 *   <li><b>Constant folding</b> of every expression ({@link ConstantFolder}).</li>
 *   <li><b>HAVING to WHERE</b>: with GROUP BY, a HAVING condition that uses no aggregate only
 *       looks at group keys, so it can filter rows before grouping instead of groups after.</li>
 *   <li><b>Predicate simplification</b>: {@code TRUE} parts of a condition are dropped, and a
 *       {@code FALSE} or {@code NULL} part makes the whole condition {@code FALSE}.</li>
 *   <li><b>Predicate pushdown</b>: each part of WHERE (and of an INNER JOIN's ON) is moved to the
 *       lowest point in the join tree that has all the columns it needs. A part that needs both
 *       sides of an INNER or CROSS join becomes part of that join's ON condition, which can turn
 *       {@code FROM a, b WHERE a.id = b.a_id} from a nested-loop cross join into a hash join.
 *       LEFT JOIN is handled carefully: only conditions on the left (preserved) side are pushed
 *       into it from WHERE, and only ON conditions on the right side are pushed into the right.</li>
 *   <li><b>Projection pruning</b>: each table scan returns only the columns the query uses.</li>
 * </ol>
 */
public final class Optimizer {

    private final Catalog catalog;

    public Optimizer(Catalog catalog) {
        this.catalog = catalog;
    }

    public OptimizedQuery optimize(Select select) {
        return optimize(select, name -> catalog.table(name).schema().columns());
    }

    /**
     * @param schemaOf columns of a table name used in FROM; the engine passes one that also knows
     *                 the queries of the WITH clause
     */
    public OptimizedQuery optimize(Select select, java.util.function.Function<String, List<Column>> schemaOf) {
        List<String> rules = new ArrayList<>();
        Select s = fold(select);
        if (!s.equals(select)) {
            rules.add("constant folding");
        }

        if (s.from() == null) {
            return new OptimizedQuery(s, Map.of(), rules);
        }
        Map<String, List<Column>> tables = new LinkedHashMap<>();
        collectTables(s.from(), tables, schemaOf);

        List<Expr> where = s.where() == null ? new ArrayList<>() : conjuncts(s.where());
        Expr having = s.having();
        if (!s.groupBy().isEmpty() && having != null) {
            List<Expr> keep = new ArrayList<>();
            for (Expr part : conjuncts(having)) {
                (ExprWalker.containsAggregate(part) ? keep : where).add(part);
            }
            if (keep.size() != conjuncts(having).size()) {
                rules.add("HAVING to WHERE");
            }
            having = keep.isEmpty() ? null : and(keep);
        }

        Pushdown pushdown = new Pushdown(tables);
        FromItem from = pushdown.push(s.from(), simplify(where));
        if (pushdown.moved > 0) {
            rules.add("predicate pushdown");
        }

        Select optimized = new Select(s.distinct(), s.items(), from, null, s.groupBy(), having,
                s.orderBy(), s.limit(), s.offset(), s.with());
        Map<String, List<String>> columns = pruneColumns(optimized, tables);
        if (!columns.isEmpty()) {
            rules.add("projection pruning");
        }
        return new OptimizedQuery(optimized, columns, rules);
    }

    // ------------------------------------------------------------------ folding

    private static Select fold(Select s) {
        List<SelectItem> items = s.items().stream().map(Optimizer::foldItem).toList();
        List<Expr> groupBy = s.groupBy().stream().map(Optimizer::foldKey).toList();
        List<OrderItem> orderBy = s.orderBy().stream()
                .map(o -> new OrderItem(foldKey(o.expr()), o.descending())).toList();
        return new Select(s.distinct(), items, s.from() == null ? null : foldFrom(s.from()),
                foldOrNull(s.where()), groupBy, foldOrNull(s.having()), orderBy,
                foldOrNull(s.limit()), foldOrNull(s.offset()), s.with());
    }

    /** Folds a select item, keeping its output column name: {@code SELECT 1 + 1} is still called "(1 + 1)". */
    private static SelectItem foldItem(SelectItem item) {
        if (item.expr() instanceof Expr.Star) {
            return item;
        }
        Expr folded = ConstantFolder.fold(item.expr());
        if (folded.equals(item.expr())) {
            return item;
        }
        String name = item.alias() != null ? item.alias()
                : item.expr() instanceof Expr.ColumnRef ref ? ref.name() : item.expr().toSql();
        return new SelectItem(folded, name);
    }

    /** GROUP BY and ORDER BY keys: an integer literal there means a position, so never fold into one. */
    private static Expr foldKey(Expr e) {
        Expr folded = ConstantFolder.fold(e);
        return folded instanceof Expr.Literal lit && lit.value() instanceof Long && !(e instanceof Expr.Literal) ? e : folded;
    }

    private static Expr foldOrNull(Expr e) {
        return e == null ? null : ConstantFolder.fold(e);
    }

    private static FromItem foldFrom(FromItem f) {
        return switch (f) {
            case FromItem.TableRef t -> t;
            case FromItem.Join j -> new FromItem.Join(foldFrom(j.left()), foldFrom(j.right()), j.type(),
                    foldOrNull(j.condition()));
            case FromItem.Filtered x -> new FromItem.Filtered(foldFrom(x.source()), ConstantFolder.fold(x.condition()));
        };
    }

    // ------------------------------------------------------------------ predicates

    static List<Expr> conjuncts(Expr e) {
        List<Expr> out = new ArrayList<>();
        if (e instanceof Expr.Binary b && b.op() == BinaryOp.AND) {
            out.addAll(conjuncts(b.left()));
            out.addAll(conjuncts(b.right()));
        } else {
            out.add(e);
        }
        return out;
    }

    static Expr and(List<Expr> parts) {
        Expr result = parts.get(0);
        for (int i = 1; i < parts.size(); i++) {
            result = new Expr.Binary(BinaryOp.AND, result, parts.get(i));
        }
        return result;
    }

    /** Drops constant TRUE parts; any constant FALSE or NULL part makes the whole condition FALSE. */
    static List<Expr> simplify(List<Expr> parts) {
        List<Expr> out = new ArrayList<>();
        for (Expr p : parts) {
            if (ConstantFolder.isConstant(p)) {
                Object value;
                try {
                    value = ConstantFolder.evaluate(p);
                } catch (RuntimeException e) {
                    out.add(p); // leave it to fail at run time, as it would have
                    continue;
                }
                if (Boolean.TRUE.equals(value)) {
                    continue;
                }
                return List.of(new Expr.Literal(false)); // FALSE, or NULL: a filter keeps no row either way
            }
            out.add(p);
        }
        return out;
    }

    // ------------------------------------------------------------------ tables and columns

    private static void collectTables(FromItem f, Map<String, List<Column>> out,
                                      java.util.function.Function<String, List<Column>> schemaOf) {
        switch (f) {
            case FromItem.TableRef t -> out.put(t.visibleName(), schemaOf.apply(t.name()));
            case FromItem.Join j -> {
                collectTables(j.left(), out, schemaOf);
                collectTables(j.right(), out, schemaOf);
            }
            case FromItem.Filtered x -> collectTables(x.source(), out, schemaOf);
        }
    }

    /**
     * Tables an expression reads from, or {@code null} if a column cannot be tied to one table
     * (an output alias, for example), in which case the expression is left where it is.
     */
    static Set<String> tablesOf(Expr e, Map<String, List<Column>> tables) {
        Set<String> out = new HashSet<>();
        boolean[] unknown = {false};
        ExprWalker.forEach(e, x -> {
            if (x instanceof Expr.ColumnRef ref) {
                String t = owner(ref, tables);
                if (t == null) {
                    unknown[0] = true;
                } else {
                    out.add(t);
                }
            }
        });
        return unknown[0] ? null : out;
    }

    private static String owner(Expr.ColumnRef ref, Map<String, List<Column>> tables) {
        if (ref.table() != null) {
            List<Column> cols = tables.get(ref.table());
            return cols != null && cols.stream().anyMatch(c -> c.name().equals(ref.name())) ? ref.table() : null;
        }
        String found = null;
        for (Map.Entry<String, List<Column>> t : tables.entrySet()) {
            if (t.getValue().stream().anyMatch(c -> c.name().equals(ref.name()))) {
                if (found != null) {
                    return null; // ambiguous
                }
                found = t.getKey();
            }
        }
        return found;
    }

    private static Set<String> namesIn(FromItem f) {
        Set<String> out = new HashSet<>();
        switch (f) {
            case FromItem.TableRef t -> out.add(t.visibleName());
            case FromItem.Join j -> {
                out.addAll(namesIn(j.left()));
                out.addAll(namesIn(j.right()));
            }
            case FromItem.Filtered x -> out.addAll(namesIn(x.source()));
        }
        return out;
    }

    private final class Pushdown {
        final Map<String, List<Column>> tables;
        int moved;

        Pushdown(Map<String, List<Column>> tables) {
            this.tables = tables;
        }

        /** Places each condition in {@code preds} at the lowest point under {@code f} that can evaluate it. */
        FromItem push(FromItem f, List<Expr> preds) {
            return switch (f) {
                case FromItem.TableRef t -> filtered(t, preds);
                case FromItem.Filtered x -> {
                    List<Expr> all = new ArrayList<>(conjuncts(x.condition()));
                    all.addAll(preds);
                    yield push(x.source(), all);
                }
                case FromItem.Join j -> join(j, preds);
            };
        }

        private FromItem join(FromItem.Join j, List<Expr> preds) {
            Set<String> leftNames = namesIn(j.left());
            Set<String> rightNames = namesIn(j.right());
            List<Expr> toLeft = new ArrayList<>();
            List<Expr> toRight = new ArrayList<>();
            List<Expr> on = new ArrayList<>();
            List<Expr> above = new ArrayList<>();
            List<Expr> onParts = j.condition() == null ? List.of() : simplify(conjuncts(j.condition()));

            if (j.type() == JoinType.LEFT) {
                for (Expr p : preds) {
                    Set<String> t = tablesOf(p, tables);
                    if (t != null && !t.isEmpty() && leftNames.containsAll(t)) {
                        toLeft.add(p);
                        moved++;
                    } else {
                        above.add(p);
                    }
                }
                for (Expr p : onParts) {
                    Set<String> t = tablesOf(p, tables);
                    if (t != null && !t.isEmpty() && rightNames.containsAll(t)) {
                        toRight.add(p);
                        moved++;
                    } else {
                        on.add(p);
                    }
                }
                FromItem left = push(j.left(), toLeft);
                FromItem right = push(j.right(), toRight);
                Expr condition = on.isEmpty() ? new Expr.Literal(true) : and(on);
                return filtered(new FromItem.Join(left, right, JoinType.LEFT, condition), above);
            }

            // INNER and CROSS: WHERE and ON conditions are interchangeable.
            List<Expr> all = new ArrayList<>(onParts);
            int fromWhere = all.size();
            all.addAll(preds);
            for (int i = 0; i < all.size(); i++) {
                Expr p = all.get(i);
                Set<String> t = tablesOf(p, tables);
                if (t == null || t.isEmpty()) {
                    (i < fromWhere ? on : above).add(p);
                } else if (leftNames.containsAll(t)) {
                    toLeft.add(p);
                    moved++;
                } else if (rightNames.containsAll(t)) {
                    toRight.add(p);
                    moved++;
                } else if (union(leftNames, rightNames).containsAll(t)) {
                    on.add(p);
                    if (i >= fromWhere) {
                        moved++;
                    }
                } else {
                    above.add(p);
                }
            }
            FromItem left = push(j.left(), toLeft);
            FromItem right = push(j.right(), toRight);
            FromItem joined = on.isEmpty()
                    ? new FromItem.Join(left, right, JoinType.CROSS, null)
                    : new FromItem.Join(left, right, JoinType.INNER, and(on));
            return filtered(joined, above);
        }

        private FromItem filtered(FromItem f, List<Expr> preds) {
            return preds.isEmpty() ? f : new FromItem.Filtered(f, and(preds));
        }
    }

    private static Set<String> union(Set<String> a, Set<String> b) {
        Set<String> u = new HashSet<>(a);
        u.addAll(b);
        return u;
    }

    /** Columns each table must return, in table order; tables that need every column are left out. */
    private static Map<String, List<String>> pruneColumns(Select s, Map<String, List<Column>> tables) {
        Map<String, Set<String>> used = new HashMap<>();
        tables.keySet().forEach(t -> used.put(t, new LinkedHashSet<>()));
        List<Expr> exprs = new ArrayList<>();
        for (SelectItem item : s.items()) {
            if (item.expr() instanceof Expr.Star star) {
                for (String t : tables.keySet()) {
                    if (star.table() == null || star.table().equals(t)) {
                        tables.get(t).forEach(c -> used.get(t).add(c.name()));
                    }
                }
            } else {
                exprs.add(item.expr());
            }
        }
        exprs.addAll(s.groupBy());
        s.orderBy().forEach(o -> exprs.add(o.expr()));
        if (s.having() != null) {
            exprs.add(s.having());
        }
        conditions(s.from(), exprs);
        for (Expr e : exprs) {
            ExprWalker.forEach(e, x -> {
                if (x instanceof Expr.ColumnRef ref) {
                    for (Map.Entry<String, List<Column>> t : tables.entrySet()) {
                        boolean qualifies = ref.table() == null || ref.table().equals(t.getKey());
                        if (qualifies && t.getValue().stream().anyMatch(c -> c.name().equals(ref.name()))) {
                            used.get(t.getKey()).add(ref.name()); // over-including on ambiguity is safe
                        }
                    }
                }
            });
        }
        Map<String, List<String>> out = new HashMap<>();
        for (Map.Entry<String, List<Column>> t : tables.entrySet()) {
            Set<String> u = used.get(t.getKey());
            if (u.size() < t.getValue().size()) {
                out.put(t.getKey(), t.getValue().stream().map(Column::name).filter(u::contains).toList());
            }
        }
        return out;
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
}
