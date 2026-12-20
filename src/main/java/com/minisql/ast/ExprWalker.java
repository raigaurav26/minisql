package com.minisql.ast;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Generic traversal and rewriting of expression trees. Subqueries are opaque: the walk does not
 * enter their SELECT, whose columns and aggregates belong to the inner query.
 */
public final class ExprWalker {

    public static final Set<String> AGGREGATES = Set.of("count", "sum", "avg", "min", "max");

    private ExprWalker() {
    }

    public static boolean isAggregate(Expr e) {
        return e instanceof Expr.FunctionCall f && AGGREGATES.contains(f.name());
    }

    /** Calls {@code visit} on every node, parents before children. */
    public static void forEach(Expr e, Consumer<Expr> visit) {
        visit.accept(e);
        for (Expr child : children(e)) {
            forEach(child, visit);
        }
    }

    public static boolean containsAggregate(Expr e) {
        boolean[] found = {false};
        forEach(e, x -> found[0] |= isAggregate(x));
        return found[0];
    }

    /** Aggregate calls in the tree, outermost only, in order of appearance. */
    public static void collectAggregates(Expr e, List<Expr.FunctionCall> out) {
        if (isAggregate(e)) {
            if (!out.contains(e)) {
                out.add((Expr.FunctionCall) e);
            }
            return;
        }
        for (Expr child : children(e)) {
            collectAggregates(child, out);
        }
    }

    /**
     * Top-down rewrite: {@code replace} returns a replacement for a node, or {@code null} to keep the
     * node and rewrite its children instead.
     */
    public static Expr rewrite(Expr e, Function<Expr, Expr> replace) {
        Expr r = replace.apply(e);
        if (r != null) {
            return r;
        }
        return switch (e) {
            case Expr.Literal l -> l;
            case Expr.ColumnRef c -> c;
            case Expr.Star s -> s;
            case Expr.Unary u -> new Expr.Unary(u.op(), rewrite(u.operand(), replace));
            case Expr.Binary b -> new Expr.Binary(b.op(), rewrite(b.left(), replace), rewrite(b.right(), replace));
            case Expr.IsNull n -> new Expr.IsNull(rewrite(n.operand(), replace), n.negated());
            case Expr.InList in -> new Expr.InList(rewrite(in.operand(), replace), all(in.values(), replace), in.negated());
            case Expr.Between b -> new Expr.Between(rewrite(b.operand(), replace), rewrite(b.low(), replace),
                    rewrite(b.high(), replace), b.negated());
            case Expr.Like l -> new Expr.Like(rewrite(l.operand(), replace), rewrite(l.pattern(), replace), l.negated());
            case Expr.FunctionCall f -> new Expr.FunctionCall(f.name(), all(f.args(), replace), f.distinct());
            case Expr.ScalarSubquery q -> q;
            case Expr.Exists x -> x;
            case Expr.InSubquery in -> new Expr.InSubquery(rewrite(in.operand(), replace), in.query(), in.negated());
            case Expr.Case c -> new Expr.Case(
                    c.operand() == null ? null : rewrite(c.operand(), replace),
                    c.whens().stream().map(w -> new Expr.When(rewrite(w.condition(), replace), rewrite(w.result(), replace))).toList(),
                    c.elseResult() == null ? null : rewrite(c.elseResult(), replace));
        };
    }

    private static List<Expr> all(List<Expr> exprs, Function<Expr, Expr> replace) {
        return exprs.stream().map(x -> rewrite(x, replace)).toList();
    }

    public static List<Expr> children(Expr e) {
        List<Expr> out = new ArrayList<>();
        switch (e) {
            case Expr.Literal l -> { }
            case Expr.ColumnRef c -> { }
            case Expr.Star s -> { }
            case Expr.Unary u -> out.add(u.operand());
            case Expr.Binary b -> {
                out.add(b.left());
                out.add(b.right());
            }
            case Expr.IsNull n -> out.add(n.operand());
            case Expr.InList in -> {
                out.add(in.operand());
                out.addAll(in.values());
            }
            case Expr.Between b -> {
                out.add(b.operand());
                out.add(b.low());
                out.add(b.high());
            }
            case Expr.Like l -> {
                out.add(l.operand());
                out.add(l.pattern());
            }
            case Expr.FunctionCall f -> out.addAll(f.args());
            case Expr.ScalarSubquery q -> { }
            case Expr.Exists x -> { }
            case Expr.InSubquery in -> out.add(in.operand());
            case Expr.Case c -> {
                if (c.operand() != null) {
                    out.add(c.operand());
                }
                for (Expr.When w : c.whens()) {
                    out.add(w.condition());
                    out.add(w.result());
                }
                if (c.elseResult() != null) {
                    out.add(c.elseResult());
                }
            }
        }
        return out;
    }
}
