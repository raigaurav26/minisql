package com.minisql.exec;

import com.minisql.ast.BinaryOp;
import com.minisql.ast.Expr;
import com.minisql.ast.UnaryOp;
import com.minisql.error.QueryException;
import com.minisql.types.DataType;
import com.minisql.types.Values;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Turns an AST expression into a {@link CompiledExpr}.
 *
 * <p>Column names are resolved and types are checked once, before any row is read, so a query
 * like {@code SELECT name + 1 FROM customers} fails straight away with a type error instead of
 * part-way through the data.
 *
 * <p>NULL follows SQL rules: arithmetic, comparison and concatenation with NULL give NULL, and
 * AND, OR and NOT use three-valued logic ({@code FALSE AND NULL} is FALSE, {@code TRUE AND NULL}
 * is NULL, {@code TRUE OR NULL} is TRUE).
 */
public final class ExprCompiler {

    private ExprCompiler() {
    }

    public static CompiledExpr compile(Expr expr, Scope scope) {
        return compileNode(expr, scope).withSql(display(expr));
    }

    /**
     * SQL text of an expression without the outermost parentheses that {@link Expr#toSql()} adds,
     * so EXPLAIN shows {@code age > 30} rather than {@code (age > 30)}.
     */
    static String display(Expr expr) {
        String sql = expr.toSql();
        boolean compound = expr instanceof Expr.Binary || expr instanceof Expr.Unary || expr instanceof Expr.IsNull
                || expr instanceof Expr.InList || expr instanceof Expr.Between || expr instanceof Expr.Like
                || expr instanceof Expr.Case || expr instanceof Expr.InSubquery || expr instanceof Expr.Exists;
        return compound ? sql.substring(1, sql.length() - 1) : sql;
    }

    private static CompiledExpr compileNode(Expr expr, Scope scope) {
        return switch (expr) {
            case Expr.Literal l -> literal(l);
            case Expr.ColumnRef ref -> {
                int i = scope.resolve(ref);
                yield new CompiledExpr(row -> row[i], scope.columns().get(i).type());
            }
            case Expr.Star s -> throw new QueryException("* is only allowed in the select list");
            case Expr.Unary u -> unary(u, scope);
            case Expr.Binary b -> binary(b, scope);
            case Expr.IsNull n -> {
                CompiledExpr operand = compile(n.operand(), scope);
                boolean negated = n.negated();
                yield new CompiledExpr(row -> (operand.evaluate(row) == null) != negated, DataType.BOOL);
            }
            case Expr.FunctionCall f -> Functions.compile(f, scope);
            case Expr.InList in -> inList(in, scope);
            case Expr.Between b -> between(b, scope);
            case Expr.Like l -> like(l, scope);
            case Expr.Case c -> caseExpr(c, scope);
            case Expr.ScalarSubquery q -> Subqueries.scalar(q, scope);
            case Expr.InSubquery in -> Subqueries.in(in, scope);
            case Expr.Exists x -> Subqueries.exists(x, scope);
        };
    }

    static QueryException notYet(String feature) {
        return new QueryException(feature + " is not supported yet");
    }

    private static CompiledExpr literal(Expr.Literal l) {
        Object value = Values.fromLiteral(l.value());
        DataType type = value == null ? null : Values.typeOf(value);
        return new CompiledExpr(row -> value, type);
    }

    // ------------------------------------------------------------------ unary

    private static CompiledExpr unary(Expr.Unary u, Scope scope) {
        CompiledExpr operand = compile(u.operand(), scope);
        DataType t = operand.type();
        return switch (u.op()) {
            case NOT -> {
                requireType(t, DataType.BOOL, "NOT");
                yield new CompiledExpr(row -> {
                    Object v = operand.evaluate(row);
                    return v == null ? null : !(Boolean) v;
                }, DataType.BOOL);
            }
            case PLUS -> {
                requireNumeric(t, "unary +");
                yield operand;
            }
            case NEGATE -> {
                requireNumeric(t, "unary -");
                yield new CompiledExpr(row -> {
                    Object v = operand.evaluate(row);
                    if (v == null) {
                        return null;
                    }
                    if (v instanceof Long l) {
                        if (l == Long.MIN_VALUE) {
                            throw new QueryException("Integer overflow in -" + l);
                        }
                        return -l;
                    }
                    return -(Double) v;
                }, t);
            }
        };
    }

    // ------------------------------------------------------------------ binary

    private static CompiledExpr binary(Expr.Binary b, Scope scope) {
        CompiledExpr left = compile(b.left(), scope);
        CompiledExpr right = compile(b.right(), scope);
        BinaryOp op = b.op();
        return switch (op) {
            case AND -> and(left, right);
            case OR -> or(left, right);
            case CONCAT -> new CompiledExpr(row -> {
                Object l = left.evaluate(row);
                if (l == null) {
                    return null;
                }
                Object r = right.evaluate(row);
                return r == null ? null : Values.display(l) + Values.display(r);
            }, DataType.TEXT);
            case EQ, NOT_EQ, LT, LT_EQ, GT, GT_EQ -> comparison(op, left, right);
            case ADD, SUBTRACT, MULTIPLY, DIVIDE, MODULO -> arithmetic(op, left, right);
        };
    }

    private static CompiledExpr and(CompiledExpr left, CompiledExpr right) {
        requireType(left.type(), DataType.BOOL, "AND");
        requireType(right.type(), DataType.BOOL, "AND");
        return new CompiledExpr(row -> {
            Object l = left.evaluate(row);
            if (Boolean.FALSE.equals(l)) {
                return false;
            }
            Object r = right.evaluate(row);
            if (Boolean.FALSE.equals(r)) {
                return false;
            }
            return l == null || r == null ? null : true;
        }, DataType.BOOL);
    }

    private static CompiledExpr or(CompiledExpr left, CompiledExpr right) {
        requireType(left.type(), DataType.BOOL, "OR");
        requireType(right.type(), DataType.BOOL, "OR");
        return new CompiledExpr(row -> {
            Object l = left.evaluate(row);
            if (Boolean.TRUE.equals(l)) {
                return true;
            }
            Object r = right.evaluate(row);
            if (Boolean.TRUE.equals(r)) {
                return true;
            }
            return l == null || r == null ? null : false;
        }, DataType.BOOL);
    }

    private static CompiledExpr comparison(BinaryOp op, CompiledExpr left, CompiledExpr right) {
        checkComparable(left.type(), right.type(), op.symbol());
        return new CompiledExpr(row -> {
            Object l = left.evaluate(row);
            if (l == null) {
                return null;
            }
            Object r = right.evaluate(row);
            if (r == null) {
                return null;
            }
            int c = Values.compare(l, r);
            return switch (op) {
                case EQ -> c == 0;
                case NOT_EQ -> c != 0;
                case LT -> c < 0;
                case LT_EQ -> c <= 0;
                case GT -> c > 0;
                case GT_EQ -> c >= 0;
                default -> throw new IllegalStateException(op.name());
            };
        }, DataType.BOOL);
    }

    static void checkComparable(DataType lt, DataType rt, String what) {
        if (lt != null && rt != null && lt != rt && !(lt.isNumeric() && rt.isNumeric())) {
            throw new QueryException("Cannot compare " + lt + " with " + rt + " using " + what);
        }
    }

    // ------------------------------------------------------------------ IN, BETWEEN, LIKE

    /**
     * SQL rules: NULL IN (...) is NULL; a match is TRUE; no match is FALSE unless the list holds
     * a NULL, in which case the answer is unknown (NULL). NOT IN negates, keeping NULL as NULL,
     * so {@code 3 NOT IN (1, NULL)} is NULL and filters the row out.
     */
    private static CompiledExpr inList(Expr.InList in, Scope scope) {
        CompiledExpr operand = compile(in.operand(), scope);
        List<CompiledExpr> values = new ArrayList<>();
        for (Expr v : in.values()) {
            CompiledExpr c = compile(v, scope);
            checkComparable(operand.type(), c.type(), "IN");
            values.add(c);
        }
        boolean negated = in.negated();
        return new CompiledExpr(row -> {
            Object x = operand.evaluate(row);
            if (x == null) {
                return null;
            }
            boolean sawNull = false;
            for (CompiledExpr c : values) {
                Object v = c.evaluate(row);
                if (v == null) {
                    sawNull = true;
                } else if (Values.equal(x, v)) {
                    return !negated;
                }
            }
            return sawNull ? null : negated;
        }, DataType.BOOL);
    }

    /** {@code x BETWEEN a AND b} is {@code x >= a AND x <= b}, with the same NULL rules. */
    private static CompiledExpr between(Expr.Between b, Scope scope) {
        Expr range = new Expr.Binary(BinaryOp.AND,
                new Expr.Binary(BinaryOp.GT_EQ, b.operand(), b.low()),
                new Expr.Binary(BinaryOp.LT_EQ, b.operand(), b.high()));
        return compile(b.negated() ? new Expr.Unary(UnaryOp.NOT, range) : range, scope);
    }

    private static CompiledExpr like(Expr.Like l, Scope scope) {
        CompiledExpr operand = compile(l.operand(), scope);
        CompiledExpr pattern = compile(l.pattern(), scope);
        requireType(operand.type(), DataType.TEXT, "LIKE");
        requireType(pattern.type(), DataType.TEXT, "LIKE pattern");
        boolean negated = l.negated();
        return new CompiledExpr(row -> {
            Object s = operand.evaluate(row);
            if (s == null) {
                return null;
            }
            Object p = pattern.evaluate(row);
            return p == null ? null : Like.matches((String) s, (String) p) != negated;
        }, DataType.BOOL);
    }

    // ------------------------------------------------------------------ CASE

    /** Branches are evaluated lazily: only the chosen result is computed. */
    private static CompiledExpr caseExpr(Expr.Case c, Scope scope) {
        CompiledExpr operand = c.operand() == null ? null : compile(c.operand(), scope);
        List<CompiledExpr> conditions = new ArrayList<>();
        List<CompiledExpr> results = new ArrayList<>();
        for (Expr.When w : c.whens()) {
            CompiledExpr cond = compile(w.condition(), scope);
            if (operand == null) {
                requireType(cond.type(), DataType.BOOL, "WHEN");
            } else {
                checkComparable(operand.type(), cond.type(), "CASE");
            }
            conditions.add(cond);
            results.add(compile(w.result(), scope));
        }
        CompiledExpr elseResult = c.elseResult() == null ? null : compile(c.elseResult(), scope);
        List<CompiledExpr> all = new ArrayList<>(results);
        if (elseResult != null) {
            all.add(elseResult);
        }
        DataType type = unify("CASE results", all);
        return new CompiledExpr(row -> {
            Object x = operand == null ? null : operand.evaluate(row);
            for (int i = 0; i < conditions.size(); i++) {
                Object v = conditions.get(i).evaluate(row);
                boolean hit = operand == null
                        ? Boolean.TRUE.equals(v)
                        : x != null && v != null && Values.equal(x, v);
                if (hit) {
                    return widen(results.get(i).evaluate(row), type);
                }
            }
            return elseResult == null ? null : widen(elseResult.evaluate(row), type);
        }, type);
    }

    /**
     * Common type of several expressions that can each be the result (CASE branches, COALESCE
     * arguments). NULL-typed ones are ignored; INT and DOUBLE together give DOUBLE.
     */
    static DataType unify(String what, List<CompiledExpr> exprs) {
        DataType type = null;
        for (CompiledExpr e : exprs) {
            DataType t = e.type();
            if (t == null || t == type) {
                continue;
            }
            if (type == null) {
                type = t;
            } else if (type.isNumeric() && t.isNumeric()) {
                type = DataType.DOUBLE;
            } else {
                throw new QueryException(what + " must have the same type, got " + type + " and " + t);
            }
        }
        return type;
    }

    /** Converts an INT value to DOUBLE when the unified type is DOUBLE. */
    static Object widen(Object value, DataType type) {
        return type == DataType.DOUBLE && value instanceof Long l ? (Object) l.doubleValue() : value;
    }

    private static CompiledExpr arithmetic(BinaryOp op, CompiledExpr left, CompiledExpr right) {
        requireNumeric(left.type(), op.symbol());
        requireNumeric(right.type(), op.symbol());
        DataType type = left.type() == DataType.DOUBLE || right.type() == DataType.DOUBLE
                ? DataType.DOUBLE
                : left.type() == null && right.type() == null ? null : DataType.INT;
        return new CompiledExpr(row -> {
            Object l = left.evaluate(row);
            if (l == null) {
                return null;
            }
            Object r = right.evaluate(row);
            if (r == null) {
                return null;
            }
            if (l instanceof Long a && r instanceof Long b) {
                return longMath(op, a, b);
            }
            return doubleMath(op, ((Number) l).doubleValue(), ((Number) r).doubleValue());
        }, type);
    }

    private static Object longMath(BinaryOp op, long a, long b) {
        try {
            return switch (op) {
                case ADD -> Math.addExact(a, b);
                case SUBTRACT -> Math.subtractExact(a, b);
                case MULTIPLY -> Math.multiplyExact(a, b);
                case DIVIDE -> {
                    checkDivisor(b == 0);
                    yield Math.divideExact(a, b);
                }
                case MODULO -> {
                    checkDivisor(b == 0);
                    yield a % b;
                }
                default -> throw new IllegalStateException(op.name());
            };
        } catch (ArithmeticException overflow) {
            throw new QueryException("Integer overflow in " + a + " " + op.symbol() + " " + b);
        }
    }

    private static Object doubleMath(BinaryOp op, double a, double b) {
        return switch (op) {
            case ADD -> a + b;
            case SUBTRACT -> a - b;
            case MULTIPLY -> a * b;
            case DIVIDE -> {
                checkDivisor(b == 0);
                yield a / b;
            }
            case MODULO -> {
                checkDivisor(b == 0);
                yield a % b;
            }
            default -> throw new IllegalStateException(op.name());
        };
    }

    private static void checkDivisor(boolean zero) {
        if (zero) {
            throw new QueryException("Division by zero");
        }
    }

    static void requireType(DataType actual, DataType expected, String what) {
        if (actual != null && actual != expected) {
            throw new QueryException(what + " needs " + expected + " but got " + actual);
        }
    }

    static void requireNumeric(DataType actual, String what) {
        if (actual != null && !actual.isNumeric()) {
            throw new QueryException(what + " needs a number but got " + actual);
        }
    }

    static String upper(String name) {
        return name.toUpperCase(Locale.ROOT);
    }
}
