package com.minisql.differential;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Generates random, type-correct SQL in the subset that minisql and H2 both support with the
 * same meaning. Every fragment is produced twice, once per dialect: they differ only where the
 * two engines spell the same thing differently (decimal literals, where NULLs sort, AVG over
 * integers), so a difference in the answers is a real difference in behavior.
 */
final class QueryGenerator {

    /** A fragment of SQL in both dialects. */
    record Sql(String mini, String h2) {
        static Sql of(String both) {
            return new Sql(both, both);
        }

        Sql wrap(String before, String after) {
            return new Sql(before + mini + after, before + h2 + after);
        }

        static Sql join(String sep, List<Sql> parts) {
            return new Sql(String.join(sep, parts.stream().map(Sql::mini).toList()),
                    String.join(sep, parts.stream().map(Sql::h2).toList()));
        }

        static Sql concat(Object... parts) {
            StringBuilder m = new StringBuilder();
            StringBuilder h = new StringBuilder();
            for (Object p : parts) {
                if (p instanceof Sql s) {
                    m.append(s.mini);
                    h.append(s.h2);
                } else {
                    m.append(p);
                    h.append(p);
                }
            }
            return new Sql(m.toString(), h.toString());
        }
    }

    enum Type { INT, DOUBLE, TEXT, BOOL }

    record Col(String ref, Type type) {
    }

    record Table(String name, List<Col> columns) {
    }

    static final List<Table> TABLES = List.of(
            new Table("ta", List.of(new Col("i1", Type.INT), new Col("i2", Type.INT), new Col("d1", Type.DOUBLE),
                    new Col("s1", Type.TEXT), new Col("b1", Type.BOOL))),
            new Table("tb", List.of(new Col("i1", Type.INT), new Col("d1", Type.DOUBLE), new Col("s1", Type.TEXT))),
            new Table("tc", List.of(new Col("i1", Type.INT), new Col("s1", Type.TEXT))));

    private static final String[] WORDS = {"a", "ab", "b", "ba", "abc", "c", "A", "bab"};
    private static final String[] PATTERNS = {"a%", "%b%", "_b%", "%", "a_", "%c"};

    private final Random random;
    private int aliasCounter;

    QueryGenerator(Random random) {
        this.random = random;
    }

    // ---------------------------------------------------------------- data

    /** CREATE TABLE in both dialects. */
    static Sql createTable(Table t) {
        List<Sql> cols = new ArrayList<>();
        for (Col c : t.columns()) {
            String h2 = switch (c.type()) {
                case INT -> "BIGINT";
                case DOUBLE -> "DOUBLE PRECISION";
                case TEXT -> "VARCHAR";
                case BOOL -> "BOOLEAN";
            };
            cols.add(new Sql(c.ref() + " " + c.type().name().toLowerCase(), c.ref() + " " + h2));
        }
        return Sql.concat("CREATE TABLE ", t.name(), " (", Sql.join(", ", cols), ")");
    }

    /** INSERT with random rows (duplicates and NULLs included), or null for an empty table. */
    String insertRows(Table t) {
        int n = random.nextInt(5) == 0 ? 0 : 1 + random.nextInt(12);
        if (n == 0) {
            return null;
        }
        List<String> rows = new ArrayList<>();
        for (int r = 0; r < n; r++) {
            List<String> values = new ArrayList<>();
            for (Col c : t.columns()) {
                values.add(random.nextInt(5) == 0 ? "NULL" : value(c.type()));
            }
            rows.add("(" + String.join(", ", values) + ")");
        }
        return "INSERT INTO " + t.name() + " VALUES " + String.join(", ", rows);
    }

    private String value(Type type) {
        return switch (type) {
            case INT -> Integer.toString(random.nextInt(16) - 5);
            // quarters are exact in binary, so sums do not depend on the order of addition
            case DOUBLE -> Double.toString((random.nextInt(41) - 10) / 4.0);
            case TEXT -> "'" + WORDS[random.nextInt(WORDS.length)] + "'";
            case BOOL -> random.nextBoolean() ? "TRUE" : "FALSE";
        };
    }

    // ---------------------------------------------------------------- queries

    /** One random query: plain, join, aggregate, or a WITH query over one of those. */
    Sql query() {
        aliasCounter = 0;
        return switch (random.nextInt(10)) {
            case 0, 1, 2 -> plain(source(false));
            case 3, 4, 5 -> plain(source(true));
            case 6, 7 -> aggregate(source(random.nextBoolean()));
            case 8 -> withQuery();
            default -> setLike();
        };
    }

    /** A FROM clause and the columns it makes visible. */
    record Source(Sql from, List<Col> columns) {
    }

    private Source table(Table t) {
        String alias = "t" + (aliasCounter++);
        List<Col> cols = t.columns().stream().map(c -> new Col(alias + "." + c.ref(), c.type())).toList();
        return new Source(Sql.of(t.name() + " " + alias), cols);
    }

    private Source source(boolean join) {
        Source left = table(pick(TABLES));
        if (!join) {
            return left;
        }
        int joins = random.nextInt(4) == 0 ? 2 : 1;
        for (int j = 0; j < joins; j++) {
            Source right = table(pick(TABLES));
            List<Col> both = new ArrayList<>(left.columns());
            both.addAll(right.columns());
            Sql from;
            switch (random.nextInt(5)) {
                case 0 -> from = Sql.concat(left.from(), " CROSS JOIN ", right.from());
                case 1 -> from = Sql.concat(left.from(), " LEFT JOIN ", right.from(), " ON ", joinCondition(left, right, both));
                case 2 -> from = Sql.concat(left.from(), " LEFT JOIN ", right.from(), " ON ", joinCondition(left, right, both));
                default -> from = Sql.concat(left.from(), " JOIN ", right.from(), " ON ", joinCondition(left, right, both));
            }
            left = new Source(from, both);
        }
        return left;
    }

    private Sql joinCondition(Source left, Source right, List<Col> both) {
        Col a = pick(of(left.columns(), Type.INT));
        Col b = pick(of(right.columns(), Type.INT));
        Sql eq = Sql.of(a.ref() + " = " + b.ref());
        if (random.nextInt(3) == 0) {
            return Sql.concat(eq, " AND ", bool(both, 1, false));
        }
        if (random.nextInt(8) == 0) {
            return bool(both, 2, false); // no equality: nested-loop join
        }
        return eq;
    }

    private Sql plain(Source src) {
        boolean distinct = random.nextInt(4) == 0;
        List<Sql> items = new ArrayList<>();
        for (int i = 0, n = 1 + random.nextInt(3); i < n; i++) {
            items.add(expr(randomType(), src.columns(), 2, true));
        }
        Sql sql = Sql.concat("SELECT ", distinct ? "DISTINCT " : "", Sql.join(", ", items), " FROM ", src.from());
        if (random.nextInt(4) != 0) {
            sql = Sql.concat(sql, " WHERE ", bool(src.columns(), 3, true));
        }
        return orderAndLimit(sql, items.size());
    }

    /** ORDER BY every output column, so the order is fully defined; then maybe LIMIT/OFFSET. */
    private Sql orderAndLimit(Sql sql, int columns) {
        if (random.nextInt(3) != 0) {
            return sql;
        }
        List<Sql> keys = new ArrayList<>();
        for (int i = 1; i <= columns; i++) {
            String dir = random.nextBoolean() ? " DESC" : "";
            keys.add(new Sql(i + dir, i + dir + " NULLS LAST"));
        }
        sql = Sql.concat(sql, " ORDER BY ", Sql.join(", ", keys));
        if (random.nextBoolean()) {
            sql = Sql.concat(sql, " LIMIT ", random.nextInt(6));
            if (random.nextBoolean()) {
                sql = Sql.concat(sql, " OFFSET ", random.nextInt(4));
            }
        }
        return sql;
    }

    private Sql aggregate(Source src) {
        List<Sql> items = new ArrayList<>();
        List<Sql> keys = new ArrayList<>();
        if (random.nextInt(4) != 0) {
            for (int i = 0, n = 1 + random.nextInt(2); i < n; i++) {
                Col c = pick(src.columns());
                keys.add(Sql.of(c.ref()));
            }
            items.addAll(keys);
        }
        for (int i = 0, n = 1 + random.nextInt(3); i < n; i++) {
            items.add(aggregateCall(src.columns()));
        }
        Sql sql = Sql.concat("SELECT ", Sql.join(", ", items), " FROM ", src.from());
        if (random.nextBoolean()) {
            sql = Sql.concat(sql, " WHERE ", bool(src.columns(), 2, true));
        }
        if (!keys.isEmpty()) {
            sql = Sql.concat(sql, " GROUP BY ", Sql.join(", ", keys));
            if (random.nextInt(3) == 0) {
                sql = Sql.concat(sql, " HAVING ", aggregateCall(src.columns(), Type.INT), " > ", random.nextInt(4));
            }
        }
        return orderAndLimit(sql, items.size());
    }

    private Sql aggregateCall(List<Col> cols) {
        return aggregateCall(cols, null);
    }

    /** An aggregate; with {@code type} INT it is one whose result is an integer (COUNT or SUM of ints). */
    private Sql aggregateCall(List<Col> cols, Type type) {
        int kind = type == Type.INT ? random.nextInt(3) : random.nextInt(7);
        return switch (kind) {
            case 0 -> Sql.of("COUNT(*)");
            case 1 -> expr(randomType(), cols, 1, false).wrap(random.nextBoolean() ? "COUNT(DISTINCT " : "COUNT(", ")");
            case 2 -> expr(Type.INT, cols, 1, false).wrap("SUM(", ")");
            case 3 -> expr(Type.DOUBLE, cols, 1, false).wrap("SUM(", ")");
            case 4 -> {
                Sql arg = expr(random.nextBoolean() ? Type.INT : Type.DOUBLE, cols, 1, false);
                // H2 averages integers as exact decimals; minisql uses doubles, as does H2 for doubles
                yield new Sql("AVG(" + arg.mini() + ")", "AVG(CAST(" + arg.h2() + " AS DOUBLE PRECISION))");
            }
            case 5 -> expr(pick(List.of(Type.INT, Type.DOUBLE, Type.TEXT)), cols, 1, false).wrap("MIN(", ")");
            default -> expr(pick(List.of(Type.INT, Type.DOUBLE, Type.TEXT)), cols, 1, false).wrap("MAX(", ")");
        };
    }

    /** WITH w AS (plain query with named columns) SELECT ... FROM w ... */
    private Sql withQuery() {
        Source inner = source(random.nextBoolean());
        List<Sql> items = new ArrayList<>();
        List<Col> wcols = new ArrayList<>();
        for (int i = 0, n = 1 + random.nextInt(3); i < n; i++) {
            Type t = randomType();
            items.add(Sql.concat(expr(t, inner.columns(), 2, true), " AS c" + i));
            wcols.add(new Col("c" + i, t));
        }
        Sql def = Sql.concat("SELECT ", Sql.join(", ", items), " FROM ", inner.from());
        if (random.nextBoolean()) {
            def = Sql.concat(def, " WHERE ", bool(inner.columns(), 2, false));
        }
        String alias = "w" + (aliasCounter++);
        List<Col> visible = wcols.stream().map(c -> new Col(alias + "." + c.ref(), c.type())).toList();
        Source src = new Source(Sql.of("w " + alias), visible);
        Sql body = random.nextBoolean() ? plain(src) : aggregate(src);
        return Sql.concat("WITH w AS (", def, ") ", body);
    }

    /** A query whose filter is a subquery membership test, to stress IN / NOT IN with NULLs. */
    private Sql setLike() {
        Source src = source(false);
        Col c = pick(of(src.columns(), Type.INT));
        Sql sql = Sql.concat("SELECT ", c.ref(), " FROM ", src.from(), " WHERE ",
                random.nextBoolean() ? c.ref() + " IN " : c.ref() + " NOT IN ", intSubquery());
        return orderAndLimit(sql, 1);
    }

    // ---------------------------------------------------------------- expressions

    private Sql expr(Type type, List<Col> cols, int depth, boolean subqueries) {
        return switch (type) {
            case INT -> intExpr(cols, depth, subqueries);
            case DOUBLE -> doubleExpr(cols, depth, subqueries);
            case TEXT -> textExpr(cols, depth);
            case BOOL -> bool(cols, depth, subqueries);
        };
    }

    private Sql intExpr(List<Col> cols, int depth, boolean subqueries) {
        List<Col> ints = of(cols, Type.INT);
        if (depth <= 0 || random.nextInt(3) == 0) {
            return random.nextInt(3) == 0 || ints.isEmpty() ? intLiteral() : Sql.of(pick(ints).ref());
        }
        int d = depth - 1;
        return switch (random.nextInt(11)) {
            case 0 -> Sql.concat("(", intExpr(cols, d, subqueries), " + ", intExpr(cols, d, subqueries), ")");
            case 1 -> Sql.concat("(", intExpr(cols, d, subqueries), " - ", intExpr(cols, d, subqueries), ")");
            case 2 -> Sql.concat("(", intExpr(cols, d, subqueries), " * ", intExpr(cols, d, subqueries), ")");
            case 3 -> Sql.concat("(", intExpr(cols, d, subqueries), " / ", 2 + random.nextInt(3), ")");
            case 4 -> Sql.concat("(", intExpr(cols, d, subqueries), " % ", 2 + random.nextInt(3), ")");
            case 5 -> random.nextBoolean() ? intExpr(cols, d, subqueries).wrap("ABS(", ")")
                    : Sql.concat("ROUND(", intExpr(cols, d, subqueries), ", ", random.nextInt(3) - 1, ")");
            case 6 -> intExpr(cols, d, subqueries).wrap("(- ", ")");
            case 7 -> textExpr(cols, d).wrap("LENGTH(", ")");
            case 8 -> Sql.concat("CASE WHEN ", bool(cols, d, subqueries), " THEN ", intExpr(cols, d, subqueries),
                    " ELSE ", intExpr(cols, d, subqueries), " END");
            case 9 -> Sql.concat("COALESCE(", intExpr(cols, d, subqueries), ", ", intExpr(cols, d, subqueries), ")");
            default -> subqueries ? scalarSubquery(Type.INT) : intLiteral();
        };
    }

    private Sql intLiteral() {
        int v = random.nextInt(16) - 5;
        return Sql.of(v < 0 ? "(" + v + ")" : Integer.toString(v));
    }

    private Sql doubleExpr(List<Col> cols, int depth, boolean subqueries) {
        List<Col> doubles = of(cols, Type.DOUBLE);
        if (depth <= 0 || random.nextInt(3) == 0) {
            if (random.nextInt(3) == 0 || doubles.isEmpty()) {
                String v = Double.toString((random.nextInt(21) - 5) / 4.0);
                String m = v.startsWith("-") ? "(" + v + ")" : v;
                return new Sql(m, "CAST(" + v + " AS DOUBLE PRECISION)");
            }
            return Sql.of(pick(doubles).ref());
        }
        int d = depth - 1;
        String op = pick(List.of(" + ", " - ", " * "));
        return switch (random.nextInt(6)) {
            case 0 -> Sql.concat("(", doubleExpr(cols, d, subqueries), op, intExpr(cols, d, subqueries), ")");
            case 1 -> Sql.concat("(", doubleExpr(cols, d, subqueries), op, doubleExpr(cols, d, subqueries), ")");
            case 2 -> divideByTwo(doubleExpr(cols, d, subqueries));
            case 3 -> random.nextBoolean() ? doubleExpr(cols, d, subqueries).wrap("ABS(", ")")
                    : Sql.concat("ROUND(", doubleExpr(cols, d, subqueries), ", ", random.nextInt(3) - 1, ")");
            case 4 -> Sql.concat("COALESCE(", doubleExpr(cols, d, subqueries), ", ", doubleExpr(cols, d, subqueries), ")");
            default -> subqueries ? scalarSubquery(Type.DOUBLE) : doubleExpr(cols, 0, false);
        };
    }

    private static Sql divideByTwo(Sql x) {
        return new Sql("(" + x.mini() + " / 2.0)", "(" + x.h2() + " / CAST(2 AS DOUBLE PRECISION))");
    }

    private Sql textExpr(List<Col> cols, int depth) {
        List<Col> texts = of(cols, Type.TEXT);
        if (depth <= 0 || random.nextInt(3) == 0) {
            return random.nextInt(3) == 0 || texts.isEmpty()
                    ? Sql.of("'" + pick(List.of(WORDS)) + "'") : Sql.of(pick(texts).ref());
        }
        int d = depth - 1;
        return switch (random.nextInt(4)) {
            case 0 -> textExpr(cols, d).wrap(random.nextBoolean() ? "UPPER(" : "LOWER(", ")");
            case 1 -> Sql.concat("(", textExpr(cols, d), " || ", textExpr(cols, d), ")");
            case 2 -> Sql.concat("COALESCE(", textExpr(cols, d), ", ", textExpr(cols, d), ")");
            default -> Sql.concat("CASE WHEN ", bool(cols, d, false), " THEN ", textExpr(cols, d),
                    " ELSE ", textExpr(cols, d), " END");
        };
    }

    private Sql bool(List<Col> cols, int depth, boolean subqueries) {
        List<Col> bools = of(cols, Type.BOOL);
        if (depth <= 0) {
            return bools.isEmpty() || random.nextBoolean() ? comparison(cols, 0, false) : Sql.of(pick(bools).ref());
        }
        int d = depth - 1;
        return switch (random.nextInt(subqueries ? 13 : 10)) {
            case 0, 1 -> comparison(cols, d, subqueries);
            case 2 -> Sql.concat("(", bool(cols, d, subqueries), " AND ", bool(cols, d, subqueries), ")");
            case 3 -> Sql.concat("(", bool(cols, d, subqueries), " OR ", bool(cols, d, subqueries), ")");
            case 4 -> bool(cols, d, subqueries).wrap("(NOT ", ")");
            case 5 -> expr(randomType(), cols, d, false).wrap("(", random.nextBoolean() ? " IS NULL)" : " IS NOT NULL)");
            case 6 -> Sql.concat("(", textExpr(cols, d), random.nextBoolean() ? " LIKE '" : " NOT LIKE '",
                    pick(List.of(PATTERNS)), "')");
            case 7 -> {
                List<Sql> list = new ArrayList<>();
                for (int i = 0, n = 1 + random.nextInt(3); i < n; i++) {
                    list.add(intLiteral());
                }
                yield Sql.concat("(", intExpr(cols, d, false), random.nextBoolean() ? " IN (" : " NOT IN (",
                        Sql.join(", ", list), "))");
            }
            case 8 -> Sql.concat("(", intExpr(cols, d, false), random.nextBoolean() ? " BETWEEN " : " NOT BETWEEN ",
                    intLiteral(), " AND ", intLiteral(), ")");
            case 9 -> bools.isEmpty() ? comparison(cols, d, false) : Sql.of(pick(bools).ref());
            case 10 -> Sql.concat("(", intExpr(cols, d, false), random.nextBoolean() ? " IN " : " NOT IN ", intSubquery(), ")");
            case 11 -> Sql.concat("(", random.nextBoolean() ? "EXISTS " : "NOT EXISTS ", existsSubquery(), ")");
            default -> comparison(cols, d, true);
        };
    }

    private Sql comparison(List<Col> cols, int depth, boolean subqueries) {
        String op = pick(List.of(" = ", " <> ", " < ", " <= ", " > ", " >= "));
        if (random.nextInt(4) == 0) {
            return Sql.concat("(", textExpr(cols, depth), op, textExpr(cols, depth), ")");
        }
        Type left = random.nextBoolean() ? Type.INT : Type.DOUBLE;
        Type right = random.nextBoolean() ? Type.INT : Type.DOUBLE;
        return Sql.concat("(", expr(left, cols, depth, subqueries), op, expr(right, cols, depth, subqueries), ")");
    }

    // ---------------------------------------------------------------- subqueries (uncorrelated)

    private Sql intSubquery() {
        Source src = table(pick(TABLES));
        Col c = pick(of(src.columns(), Type.INT));
        Sql sql = Sql.concat("(SELECT ", c.ref(), " FROM ", src.from());
        if (random.nextBoolean()) {
            sql = Sql.concat(sql, " WHERE ", bool(src.columns(), 1, false));
        }
        return Sql.concat(sql, ")");
    }

    private Sql existsSubquery() {
        Source src = table(pick(TABLES));
        return Sql.concat("(SELECT 1 FROM ", src.from(), " WHERE ", bool(src.columns(), 1, false), ")");
    }

    /** An aggregate subquery, which returns exactly one row. */
    private Sql scalarSubquery(Type type) {
        Source src = table(pick(TABLES));
        Sql agg = type == Type.INT
                ? (random.nextBoolean() ? Sql.of("COUNT(*)") : expr(Type.INT, src.columns(), 0, false).wrap(random.nextBoolean() ? "MAX(" : "MIN(", ")"))
                : expr(Type.DOUBLE, src.columns(), 0, false).wrap(random.nextBoolean() ? "MAX(" : "SUM(", ")");
        Sql sql = Sql.concat("(SELECT ", agg, " FROM ", src.from());
        if (random.nextBoolean()) {
            sql = Sql.concat(sql, " WHERE ", bool(src.columns(), 1, false));
        }
        return Sql.concat(sql, ")");
    }

    // ---------------------------------------------------------------- helpers

    private Type randomType() {
        return pick(List.of(Type.INT, Type.INT, Type.DOUBLE, Type.TEXT, Type.BOOL));
    }

    private static List<Col> of(List<Col> cols, Type type) {
        return cols.stream().filter(c -> c.type() == type).toList();
    }

    private <T> T pick(List<T> list) {
        return list.get(random.nextInt(list.size()));
    }
}
