package com.minisql.optimizer;

import com.minisql.ast.Expr;
import com.minisql.ast.ExprWalker;
import com.minisql.exec.CompiledExpr;
import com.minisql.exec.ExprCompiler;
import com.minisql.exec.Scope;

import java.math.BigDecimal;
import java.util.List;

/**
 * Replaces constant sub-expressions with their value at plan time: {@code price > 10 * 100}
 * becomes {@code price > 1000}, so the multiplication runs once instead of once per row.
 *
 * <p>A sub-expression is constant when it has no column references and no aggregates. Folding is
 * skipped when evaluating it fails (such as {@code 1 / 0}, which then fails only if a row needs
 * it, as before) and when the result is NULL from an expression with a type, so the static type
 * that later checks see never changes.
 */
final class ConstantFolder {

    private static final Scope NO_COLUMNS = new Scope(List.of());

    private ConstantFolder() {
    }

    static Expr fold(Expr expr) {
        return ExprWalker.rewrite(expr, ConstantFolder::foldIfConstant);
    }

    /** The folded literal for a maximal constant sub-tree, or {@code null} to keep descending. */
    private static Expr foldIfConstant(Expr e) {
        if (e instanceof Expr.Literal) {
            return e;
        }
        if (!isConstant(e)) {
            return null;
        }
        try {
            CompiledExpr compiled = ExprCompiler.compile(e, NO_COLUMNS);
            Object value = compiled.evaluate(new Object[0]);
            Expr.Literal literal = toLiteral(value);
            if (literal == null || (value == null && compiled.type() != null)) {
                return e;
            }
            return literal;
        } catch (RuntimeException cannotFold) {
            return e;
        }
    }

    /** Value of a constant expression; throws if it cannot be evaluated. */
    static Object evaluate(Expr e) {
        return ExprCompiler.compile(e, NO_COLUMNS).evaluate(new Object[0]);
    }

    static boolean isConstant(Expr e) {
        boolean[] variable = {false};
        ExprWalker.forEach(e, x -> variable[0] |= x instanceof Expr.ColumnRef || x instanceof Expr.Star
                || ExprWalker.isAggregate(x)
                // Subqueries read tables; they must not run while the plan is being built.
                || x instanceof Expr.ScalarSubquery || x instanceof Expr.InSubquery || x instanceof Expr.Exists);
        return !variable[0];
    }

    private static Expr.Literal toLiteral(Object value) {
        return switch (value) {
            case null -> Expr.Literal.NULL;
            case Double d -> Double.isFinite(d) ? new Expr.Literal(BigDecimal.valueOf(d)) : null;
            default -> new Expr.Literal(value);
        };
    }
}
