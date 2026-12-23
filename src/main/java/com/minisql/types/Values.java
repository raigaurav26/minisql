package com.minisql.types;

import java.math.BigDecimal;
import java.util.Locale;
import java.util.regex.Pattern;

/** Operations on runtime values ({@code Long}, {@code Double}, {@code String}, {@code Boolean} or {@code null}). */
public final class Values {

    private static final Pattern INTEGER = Pattern.compile("[+-]?\\d+");
    private static final Pattern DECIMAL = Pattern.compile("[+-]?(\\d+\\.?\\d*|\\.\\d+)([eE][+-]?\\d+)?");

    private Values() {
    }

    /** The type of a non-null value. */
    public static DataType typeOf(Object value) {
        return switch (value) {
            case Long l -> DataType.INT;
            case Double d -> DataType.DOUBLE;
            case String s -> DataType.TEXT;
            case Boolean b -> DataType.BOOL;
            case null -> throw new IllegalArgumentException("NULL has no type");
            default -> throw new IllegalArgumentException("Not a SQL value: " + value.getClass().getName());
        };
    }

    /**
     * Turns a parser literal into a runtime value. Decimal literals become {@code Double};
     * everything else is already a runtime value.
     */
    public static Object fromLiteral(Object literal) {
        return literal instanceof BigDecimal d ? d.doubleValue() : literal;
    }

    /**
     * Total order used by comparisons and sorting. INT and DOUBLE compare by numeric value.
     * Comparing other different types, or NULL, is an error: the caller handles NULL first.
     */
    public static int compare(Object a, Object b) {
        if (a == null || b == null) {
            throw new IllegalArgumentException("compare() does not accept NULL");
        }
        if (a instanceof Long x && b instanceof Long y) {
            return Long.compare(x, y);
        }
        if (a instanceof Double x && b instanceof Double y) {
            return compareDoubles(x, y);
        }
        if (a instanceof Number x && b instanceof Number y) {
            return compareNumbers(x, y);
        }
        if (a instanceof String x && b instanceof String y) {
            return x.compareTo(y);
        }
        if (a instanceof Boolean x && b instanceof Boolean y) {
            return Boolean.compare(x, y);
        }
        throw new TypeMismatchException("Cannot compare " + typeOf(a) + " with " + typeOf(b));
    }

    /** Equality with the same rules as {@link #compare}; {@code 1 = 1.0} is true. */
    public static boolean equal(Object a, Object b) {
        return compare(a, b) == 0;
    }

    /** Like {@link Double#compare} except that {@code -0.0} equals {@code 0.0}, as in SQL. */
    private static int compareDoubles(double x, double y) {
        if (x < y) {
            return -1;
        }
        if (x > y) {
            return 1;
        }
        return x == y ? 0 : Double.compare(x, y); // only NaN is left
    }

    /** Every long up to 2^53 is exactly a double, so such values can be compared as doubles. */
    private static final long EXACT_DOUBLE = 1L << 53;

    /** Exact comparison of a long and a double, without losing precision for large longs. */
    private static int compareNumbers(Number x, Number y) {
        if (fitsDouble(x) && fitsDouble(y)) {
            return compareDoubles(x.doubleValue(), y.doubleValue());
        }
        if (x instanceof Double dx && Double.isNaN(dx) || y instanceof Double dy && Double.isNaN(dy)) {
            return Double.compare(x.doubleValue(), y.doubleValue());
        }
        BigDecimal bx = x instanceof Long l ? BigDecimal.valueOf(l) : toBig(x.doubleValue());
        BigDecimal by = y instanceof Long l ? BigDecimal.valueOf(l) : toBig(y.doubleValue());
        if (bx == null || by == null) {
            return Double.compare(x.doubleValue(), y.doubleValue()); // infinities
        }
        return bx.compareTo(by);
    }

    private static boolean fitsDouble(Number n) {
        return !(n instanceof Long l) || (l <= EXACT_DOUBLE && l >= -EXACT_DOUBLE);
    }

    private static BigDecimal toBig(double d) {
        return Double.isInfinite(d) ? null : new BigDecimal(d);
    }

    /** True if the text is a whole number that fits in a long. */
    public static boolean isInteger(String text) {
        if (!INTEGER.matcher(text).matches()) {
            return false;
        }
        try {
            Long.parseLong(text);
            return true;
        } catch (NumberFormatException overflow) {
            return false;
        }
    }

    /** True if the text is a plain decimal number such as {@code 3.14}, {@code -2}, {@code 1e3}. */
    public static boolean isDecimal(String text) {
        return DECIMAL.matcher(text).matches();
    }

    /** True for {@code true} or {@code false} in any case. */
    public static boolean isBoolean(String text) {
        return text.equalsIgnoreCase("true") || text.equalsIgnoreCase("false");
    }

    /** Parses text as a value of the given type. The text must be valid for that type. */
    public static Object parse(String text, DataType type) {
        String t = type == DataType.TEXT ? text : text.trim();
        return switch (type) {
            case INT -> {
                if (!isInteger(t)) {
                    throw new IllegalArgumentException("'" + text + "' is not an int");
                }
                yield Long.parseLong(t);
            }
            case DOUBLE -> {
                if (!isDecimal(t)) {
                    throw new IllegalArgumentException("'" + text + "' is not a double");
                }
                yield Double.parseDouble(t);
            }
            case BOOL -> {
                if (!isBoolean(t)) {
                    throw new IllegalArgumentException("'" + text + "' is not a bool");
                }
                yield t.equalsIgnoreCase("true");
            }
            case TEXT -> text;
        };
    }

    /** Human-readable form: {@code NULL}, numbers without trailing zeros, booleans as {@code true}/{@code false}. */
    public static String display(Object value) {
        if (value == null) {
            return "NULL";
        }
        if (value instanceof Double d) {
            if (d == Math.rint(d) && !Double.isInfinite(d) && Math.abs(d) < 1e15) {
                return String.format(Locale.ROOT, "%.1f", d);
            }
            return d.toString();
        }
        return value.toString();
    }
}
