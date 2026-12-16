package com.minisql.exec;

import com.minisql.ast.ExprWalker;
import com.minisql.ast.Expr;
import com.minisql.error.QueryException;
import com.minisql.types.DataType;
import com.minisql.types.Values;

import java.util.HashSet;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Aggregate functions. Each group gets its own {@link Accumulator}; NULL inputs are skipped
 * (except by {@code COUNT(*)}), and SUM, AVG, MIN and MAX of no values are NULL.
 */
final class Aggregates {

    /** Running state of one aggregate for one group. */
    interface Accumulator {
        void add(Object[] row);

        Object result();
    }

    /** A compiled aggregate call: its result type and a factory for per-group state. */
    record Spec(DataType type, Supplier<Accumulator> factory) {
    }

    private Aggregates() {
    }

    static Spec compile(Expr.FunctionCall call, Scope input) {
        String shown = ExprCompiler.upper(call.name());
        if (call.isCountStar()) {
            return new Spec(DataType.INT, () -> new Accumulator() {
                long n;

                public void add(Object[] row) {
                    n++;
                }

                public Object result() {
                    return n;
                }
            });
        }
        if (call.args().size() != 1) {
            throw new QueryException(shown + " takes 1 argument but got " + call.args().size());
        }
        Expr argExpr = call.args().get(0);
        if (ExprWalker.containsAggregate(argExpr)) {
            throw new QueryException("Aggregate functions cannot be nested: " + call.toSql());
        }
        CompiledExpr arg = ExprCompiler.compile(argExpr, input);
        DataType t = arg.type();
        boolean distinct = call.distinct();
        Supplier<Accumulator> base = switch (call.name()) {
            case "count" -> Count::new;
            case "sum" -> {
                ExprCompiler.requireNumeric(t, shown);
                yield t == DataType.DOUBLE ? DoubleSum::new : LongSum::new;
            }
            case "avg" -> {
                ExprCompiler.requireNumeric(t, shown);
                yield Avg::new;
            }
            case "min" -> () -> new Extreme(false);
            case "max" -> () -> new Extreme(true);
            default -> throw new IllegalStateException(call.name());
        };
        DataType type = switch (call.name()) {
            case "count" -> DataType.INT;
            case "avg" -> DataType.DOUBLE;
            case "sum" -> t == null ? DataType.INT : t;
            default -> t;
        };
        return new Spec(type, () -> new OnValues(arg, base.get(), distinct));
    }

    /** Adapts a value accumulator to rows: evaluates the argument, skips NULLs, de-duplicates for DISTINCT. */
    private static final class OnValues implements Accumulator {
        private final CompiledExpr arg;
        private final ValueAccumulator inner;
        private final Set<RowKey> seen;

        OnValues(CompiledExpr arg, Accumulator inner, boolean distinct) {
            this.arg = arg;
            this.inner = (ValueAccumulator) inner;
            this.seen = distinct ? new HashSet<>() : null;
        }

        public void add(Object[] row) {
            Object v = arg.evaluate(row);
            if (v == null || (seen != null && !seen.add(RowKey.of(new Object[]{v})))) {
                return;
            }
            inner.addValue(v);
        }

        public Object result() {
            return inner.result();
        }
    }

    private abstract static class ValueAccumulator implements Accumulator {
        abstract void addValue(Object v);

        public final void add(Object[] row) {
            throw new UnsupportedOperationException();
        }
    }

    private static final class Count extends ValueAccumulator {
        long n;

        void addValue(Object v) {
            n++;
        }

        public Object result() {
            return n;
        }
    }

    private static final class LongSum extends ValueAccumulator {
        long sum;
        boolean any;

        void addValue(Object v) {
            long x = (Long) v;
            try {
                sum = Math.addExact(sum, x);
            } catch (ArithmeticException e) {
                throw new QueryException("Integer overflow in SUM");
            }
            any = true;
        }

        public Object result() {
            return any ? sum : null;
        }
    }

    /** Kahan-compensated sum, so adding many small doubles does not drift. */
    private static final class DoubleSum extends ValueAccumulator {
        double sum;
        double compensation;
        boolean any;

        void addValue(Object v) {
            double y = ((Number) v).doubleValue() - compensation;
            double t = sum + y;
            compensation = (t - sum) - y;
            sum = t;
            any = true;
        }

        public Object result() {
            return any ? sum : null;
        }
    }

    private static final class Avg extends ValueAccumulator {
        final DoubleSum sum = new DoubleSum();
        long n;

        void addValue(Object v) {
            sum.addValue(v);
            n++;
        }

        public Object result() {
            return n == 0 ? null : (Double) sum.result() / n;
        }
    }

    private static final class Extreme extends ValueAccumulator {
        final boolean max;
        Object best;

        Extreme(boolean max) {
            this.max = max;
        }

        void addValue(Object v) {
            if (best == null) {
                best = v;
            } else {
                int c = Values.compare(v, best);
                if (max ? c > 0 : c < 0) {
                    best = v;
                }
            }
        }

        public Object result() {
            return best;
        }
    }
}
