package com.minisql.exec;

import com.minisql.ast.BinaryOp;
import com.minisql.ast.Expr;
import com.minisql.ast.UnaryOp;
import com.minisql.error.QueryException;
import com.minisql.types.DataType;
import com.minisql.types.Values;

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
            case Expr.InList in -> throw notYet("IN");
            case Expr.Between b -> throw notYet("BETWEEN");
            case Expr.Like l -> throw notYet("LIKE");
            case Expr.Case c -> throw notYet("CASE");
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
        DataType lt = left.type();
        DataType rt = right.type();
        if (lt != null && rt != null && lt != rt && !(lt.isNumeric() && rt.isNumeric())) {
            throw new QueryException("Cannot compare " + lt + " with " + rt + " using " + op.symbol());
        }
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
