package com.minisql.exec;

import com.minisql.ast.ExprWalker;
import com.minisql.ast.Expr;
import com.minisql.error.QueryException;
import com.minisql.types.DataType;

import java.util.ArrayList;
import java.util.List;

/** Built-in scalar functions. All of them return NULL when a required argument is NULL. */
final class Functions {

    private Functions() {
    }

    static CompiledExpr compile(Expr.FunctionCall call, Scope scope) {
        String name = call.name();
        String shown = ExprCompiler.upper(name);
        if (ExprWalker.AGGREGATES.contains(name)) {
            throw new QueryException("Aggregate function " + shown + " is not allowed here");
        }
        if (call.distinct()) {
            throw new QueryException("DISTINCT is only allowed in aggregate functions, not " + shown);
        }
        List<CompiledExpr> args = new ArrayList<>();
        for (Expr arg : call.args()) {
            args.add(ExprCompiler.compile(arg, scope));
        }
        return switch (name) {
            case "upper", "lower" -> {
                arity(shown, args, 1, 1);
                ExprCompiler.requireType(args.get(0).type(), DataType.TEXT, shown);
                boolean up = name.equals("upper");
                yield unaryText(args.get(0), s -> up ? s.toUpperCase(java.util.Locale.ROOT) : s.toLowerCase(java.util.Locale.ROOT), DataType.TEXT);
            }
            case "length" -> {
                arity(shown, args, 1, 1);
                ExprCompiler.requireType(args.get(0).type(), DataType.TEXT, shown);
                yield unaryText(args.get(0), s -> (long) s.codePointCount(0, s.length()), DataType.INT);
            }
            case "abs" -> {
                arity(shown, args, 1, 1);
                CompiledExpr a = args.get(0);
                ExprCompiler.requireNumeric(a.type(), shown);
                yield new CompiledExpr(row -> {
                    Object v = a.evaluate(row);
                    if (v instanceof Long l) {
                        if (l == Long.MIN_VALUE) {
                            throw new QueryException("Integer overflow in ABS(" + l + ")");
                        }
                        return Math.abs(l);
                    }
                    return v == null ? null : Math.abs((Double) v);
                }, a.type());
            }
            case "round" -> round(shown, args);
            case "coalesce" -> coalesce(shown, args);
            default -> throw new QueryException("Unknown function " + shown);
        };
    }

    private static CompiledExpr round(String shown, List<CompiledExpr> args) {
        arity(shown, args, 1, 2);
        CompiledExpr value = args.get(0);
        ExprCompiler.requireNumeric(value.type(), shown);
        CompiledExpr digits = args.size() == 2 ? args.get(1) : null;
        if (digits != null) {
            ExprCompiler.requireType(digits.type(), DataType.INT, shown + " digits");
        }
        return new CompiledExpr(row -> {
            Object v = value.evaluate(row);
            Object d = digits == null ? 0L : digits.evaluate(row);
            if (v == null || d == null) {
                return null;
            }
            // Past these limits rounding changes nothing (or gives 0), and huge scales would be slow.
            int scale = (int) Math.max(-400, Math.min(400, (Long) d));
            if (v instanceof Long l) {
                if (scale >= 0) {
                    return l;
                }
                // ROUND(15, -1) is 20: negative digits round to tens, hundreds and so on
                java.math.BigDecimal rounded = java.math.BigDecimal.valueOf(l).setScale(scale, java.math.RoundingMode.HALF_UP);
                try {
                    return rounded.longValueExact();
                } catch (ArithmeticException e) {
                    throw new QueryException("Integer overflow in " + shown);
                }
            }
            double x = (Double) v;
            if (!Double.isFinite(x)) {
                return x;
            }
            return java.math.BigDecimal.valueOf(x).setScale(scale, java.math.RoundingMode.HALF_UP).doubleValue();
        }, value.type());
    }

    private static CompiledExpr coalesce(String shown, List<CompiledExpr> args) {
        arity(shown, args, 1, Integer.MAX_VALUE);
        DataType type = ExprCompiler.unify(shown + " arguments", args);
        return new CompiledExpr(row -> {
            for (CompiledExpr a : args) {
                Object v = a.evaluate(row);
                if (v != null) {
                    return ExprCompiler.widen(v, type);
                }
            }
            return null;
        }, type);
    }

    private static CompiledExpr unaryText(CompiledExpr arg, java.util.function.Function<String, Object> fn, DataType type) {
        return new CompiledExpr(row -> {
            Object v = arg.evaluate(row);
            return v == null ? null : fn.apply((String) v);
        }, type);
    }

    private static void arity(String shown, List<CompiledExpr> args, int min, int max) {
        if (args.size() < min || args.size() > max) {
            String expected = min == max ? String.valueOf(min)
                    : max == Integer.MAX_VALUE ? "at least " + min : min + " or " + max;
            throw new QueryException(shown + " takes " + expected + " argument" + (expected.endsWith(" 1") || expected.equals("1") ? "" : "s")
                    + " but got " + args.size());
        }
    }
}
