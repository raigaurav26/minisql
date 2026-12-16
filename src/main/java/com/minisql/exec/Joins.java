package com.minisql.exec;

import com.minisql.ast.ExprWalker;
import com.minisql.ast.BinaryOp;
import com.minisql.ast.Expr;
import com.minisql.ast.FromItem;
import com.minisql.ast.FromItem.JoinType;
import com.minisql.error.QueryException;
import com.minisql.types.DataType;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Join planning: chooses a hash join for equality conditions and a nested-loop join otherwise. */
final class Joins {

    private Joins() {
    }

    static List<BoundColumn> concat(List<BoundColumn> a, List<BoundColumn> b) {
        List<BoundColumn> all = new ArrayList<>(a);
        all.addAll(b);
        return List.copyOf(all);
    }

    static Object[] combine(Object[] left, Object[] right) {
        Object[] out = new Object[left.length + right.length];
        System.arraycopy(left, 0, out, 0, left.length);
        System.arraycopy(right, 0, out, left.length, right.length);
        return out;
    }

    /** Checks that no table name or alias appears twice in a FROM clause. */
    static void checkUniqueNames(FromItem from) {
        checkUniqueNames(from, new HashSet<>());
    }

    private static void checkUniqueNames(FromItem from, Set<String> seen) {
        switch (from) {
            case FromItem.TableRef t -> {
                if (!seen.add(t.visibleName())) {
                    throw new QueryException("Table name or alias '" + t.visibleName()
                            + "' is used more than once; give each table its own alias");
                }
            }
            case FromItem.Join j -> {
                checkUniqueNames(j.left(), seen);
                checkUniqueNames(j.right(), seen);
            }
            case FromItem.Filtered f -> checkUniqueNames(f.source(), seen);
        }
    }

    /**
     * Builds the join operator. The ON condition is split at its top-level ANDs; each
     * {@code leftExpr = rightExpr} part whose two sides have the same type becomes a hash key,
     * and everything else is checked as a residual condition.
     */
    static Operator plan(Operator left, Operator right, FromItem.Join join) {
        if (join.type() == JoinType.CROSS) {
            return new NestedLoopJoin(left, right, JoinType.CROSS, null);
        }
        Expr condition = join.condition();
        if (ExprWalker.containsAggregate(condition)) {
            throw new QueryException("Aggregate functions are not allowed in ON");
        }
        Scope leftScope = left.scope();
        Scope rightScope = right.scope();
        Scope both = new Scope(concat(left.columns(), right.columns()));
        int leftWidth = left.columns().size();

        CompiledExpr whole = ExprCompiler.compile(condition, both); // full type check and name resolution
        ExprCompiler.requireType(whole.type(), DataType.BOOL, "ON");

        List<CompiledExpr> leftKeys = new ArrayList<>();
        List<CompiledExpr> rightKeys = new ArrayList<>();
        List<Expr> residual = new ArrayList<>();
        for (Expr part : conjuncts(condition)) {
            if (part instanceof Expr.Binary b && b.op() == BinaryOp.EQ) {
                Side l = side(b.left(), both, leftWidth);
                Side r = side(b.right(), both, leftWidth);
                Expr leftSide = l == Side.LEFT && r == Side.RIGHT ? b.left() : l == Side.RIGHT && r == Side.LEFT ? b.right() : null;
                Expr rightSide = leftSide == b.left() ? b.right() : b.left();
                if (leftSide != null) {
                    CompiledExpr lk = ExprCompiler.compile(leftSide, leftScope);
                    CompiledExpr rk = ExprCompiler.compile(rightSide, rightScope);
                    // INT = DOUBLE keys would hash differently; leave those to the residual check.
                    if (lk.type() != null && lk.type() == rk.type()) {
                        leftKeys.add(lk);
                        rightKeys.add(rk);
                        continue;
                    }
                }
            }
            residual.add(part);
        }
        if (leftKeys.isEmpty()) {
            return new NestedLoopJoin(left, right, join.type(), whole);
        }
        CompiledExpr rest = residual.isEmpty() ? null : ExprCompiler.compile(and(residual), both);
        return new HashJoin(left, right, join.type(), leftKeys, rightKeys, rest);
    }

    private enum Side { NONE, LEFT, RIGHT, BOTH }

    /** Which input the columns of an expression come from. */
    private static Side side(Expr e, Scope both, int leftWidth) {
        boolean[] seen = new boolean[2];
        ExprWalker.forEach(e, x -> {
            if (x instanceof Expr.ColumnRef ref) {
                seen[both.resolve(ref) < leftWidth ? 0 : 1] = true;
            }
        });
        if (seen[0] && seen[1]) {
            return Side.BOTH;
        }
        return seen[0] ? Side.LEFT : seen[1] ? Side.RIGHT : Side.NONE;
    }

    private static List<Expr> conjuncts(Expr e) {
        List<Expr> out = new ArrayList<>();
        if (e instanceof Expr.Binary b && b.op() == BinaryOp.AND) {
            out.addAll(conjuncts(b.left()));
            out.addAll(conjuncts(b.right()));
        } else {
            out.add(e);
        }
        return out;
    }

    private static Expr and(List<Expr> parts) {
        Expr result = parts.get(0);
        for (int i = 1; i < parts.size(); i++) {
            result = new Expr.Binary(BinaryOp.AND, result, parts.get(i));
        }
        return result;
    }
}
