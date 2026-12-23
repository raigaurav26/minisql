package com.minisql.optimizer;

import com.minisql.catalog.CsvCatalog;
import com.minisql.exec.QueryEngine;
import com.minisql.exec.QueryResult;
import com.minisql.error.QueryException;
import com.minisql.parser.Parser;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.RepetitionInfo;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class OptimizerTest {

    private static final CsvCatalog CATALOG = new CsvCatalog(Path.of("data"));
    private final QueryEngine optimized = new QueryEngine(CATALOG);
    private final QueryEngine plain = new QueryEngine(CATALOG, false);

    private List<String> explain(String sql) {
        return optimized.execute("EXPLAIN " + sql).rows().stream().map(r -> (String) r[0]).toList();
    }

    private static List<List<Object>> rows(QueryResult r) {
        return r.rows().stream().map(Arrays::asList).toList();
    }

    @Test
    void filterOnOneTableMovesBelowTheJoin() {
        assertEquals(List.of(
                        "Limit(3)",
                        "└─ Sort(total DESC; top 3)",
                        "   └─ Project(city, total)",
                        "      └─ Filter(COUNT(*) > 1)",
                        "         └─ HashAggregate(group by c.city; SUM(o.amount), COUNT(*))",
                        "            └─ HashJoin(INNER, o.customer_id = c.id)",
                        "               ├─ Filter(o.quantity >= 1)",
                        "               │  └─ TableScan(orders AS o; columns: customer_id, quantity, amount)",
                        "               └─ TableScan(customers AS c; columns: id, city)"),
                explain("""
                        SELECT c.city, SUM(o.amount) AS total
                        FROM orders o JOIN customers c ON o.customer_id = c.id
                        WHERE o.quantity >= 1
                        GROUP BY c.city HAVING COUNT(*) > 1
                        ORDER BY total DESC LIMIT 3"""));
    }

    @Test
    void commaJoinWithWhereBecomesHashJoin() {
        String sql = "SELECT o.id, c.name FROM orders o, customers c WHERE o.customer_id = c.id AND c.city = 'Pune'";
        assertEquals(List.of(
                        "Project(id, name)",
                        "└─ HashJoin(INNER, o.customer_id = c.id)",
                        "   ├─ TableScan(orders AS o; columns: id, customer_id)",
                        "   └─ Filter(c.city = 'Pune')",
                        "      └─ TableScan(customers AS c; columns: id, name, city)"),
                explain(sql));
        assertTrue(plain.execute("EXPLAIN " + sql).rows().stream().anyMatch(r -> ((String) r[0]).contains("NestedLoopJoin(CROSS)")),
                "without the optimizer this is a cross join of 80 rows followed by a filter");
        assertEquals(rows(plain.execute(sql)), rows(optimized.execute(sql)));
    }

    @Test
    void leftJoinOnlyPushesSafeConditions() {
        assertEquals(List.of(
                        "Project(id, name)",
                        "└─ Filter(c.premium IS NULL)",
                        "   └─ HashJoin(LEFT, o.customer_id = c.id)",
                        "      ├─ Filter(o.amount > 2000)",
                        "      │  └─ TableScan(orders AS o; columns: id, customer_id, amount)",
                        "      └─ Filter(c.age > 30)",
                        "         └─ TableScan(customers AS c; columns: id, name, age, premium)"),
                explain("""
                        SELECT o.id, c.name FROM orders o
                        LEFT JOIN customers c ON o.customer_id = c.id AND c.age > 30
                        WHERE o.amount > 2000 AND c.premium IS NULL"""),
                "o.amount moves into the preserved side, c.age (from ON) into the right side, "
                        + "but c.premium IS NULL must stay above the join because it tests the padded NULLs");
    }

    @Test
    void constantFolding() {
        assertTrue(explain("SELECT id FROM orders WHERE amount > 10 * 100").contains("└─ Filter(amount > 1000)"));
        assertTrue(explain("SELECT id FROM orders WHERE 1 = 1 AND amount > 5").contains("└─ Filter(amount > 5)"));
        assertFalse(String.join("\n", explain("SELECT id FROM orders WHERE TRUE")).contains("Filter"));
        assertTrue(explain("SELECT id FROM orders WHERE 1 = 2 AND amount > 5").contains("└─ Filter(FALSE)"));
        assertTrue(explain("SELECT id FROM orders WHERE NULL OR FALSE").contains("└─ Filter(FALSE)"));
        assertEquals(List.of(List.of("(1 + 1)", "x")), List.of(optimized.execute("SELECT 1 + 1, 'x' || '' AS x").columns()),
                "folded columns keep their names");
        assertEquals(List.of(Arrays.asList(2L, "x")), rows(optimized.execute("SELECT 1 + 1, 'x' || '' AS x")));
    }

    @Test
    void foldingNeverTurnsAnExpressionIntoAPosition() {
        String sql = "SELECT name, age FROM customers ORDER BY 1 + 1";
        assertEquals(rows(plain.execute(sql)), rows(optimized.execute(sql)), "1 + 1 is a constant key, not column 2");
        String grouped = "SELECT COUNT(*) FROM customers GROUP BY 0 + 1";
        assertEquals(rows(plain.execute(grouped)), rows(optimized.execute(grouped)));
    }

    @Test
    void havingWithoutAggregatesMovesToWhere() {
        List<String> plan = explain("""
                SELECT city, COUNT(*) FROM customers GROUP BY city HAVING city <> 'Pune' AND COUNT(*) > 1""");
        assertEquals(List.of(
                "Project(city, COUNT(*))",
                "└─ Filter(COUNT(*) > 1)",
                "   └─ HashAggregate(group by city; COUNT(*))",
                "      └─ Filter(city <> 'Pune')",
                "         └─ TableScan(customers; columns: city)"), plan);
    }

    @Test
    void havingWithoutGroupByStaysPut() {
        String sql = "SELECT COUNT(*) FROM customers HAVING FALSE";
        assertEquals(0, optimized.execute(sql).rowCount(), "moving it to WHERE would return one row with 0");
    }

    @Test
    void scanThatNeedsNoColumns() {
        assertTrue(explain("SELECT COUNT(*) FROM customers").contains("   └─ TableScan(customers; columns: none)"), String.valueOf(explain("SELECT COUNT(*) FROM customers")));
        assertEquals(8L, optimized.execute("SELECT COUNT(*) FROM customers").get(0, 0));
    }

    @Test
    void optimizerNeverHidesOrInventsErrors() {
        QueryException e = assertThrows(QueryException.class,
                () -> optimized.execute("SELECT name FROM customers WHERE FALSE AND name + 1 = 2"));
        assertEquals("+ needs a number but got TEXT", e.getMessage());
        assertEquals(0, optimized.execute("SELECT 1 / 0 AS x FROM customers WHERE FALSE").rowCount(),
                "1 / 0 is not folded at plan time, so it only fails if a row needs it");
        assertThrows(QueryException.class, () -> optimized.execute("SELECT 1 / 0"));
    }

    @Test
    void reportsWhichRulesFired() {
        OptimizedQuery q = new Optimizer(CATALOG).optimize(Parser.parseSelect(
                "SELECT o.id FROM orders o, customers c WHERE o.customer_id = c.id AND 2 > 1 "));
        assertEquals(List.of("constant folding", "predicate pushdown", "projection pruning"), q.rulesApplied());
        assertEquals(List.of("id", "customer_id"), q.scanColumns().get("o"));
        assertEquals(List.of("id"), q.scanColumns().get("c"));
        assertNull(q.select().where());
        assertEquals(List.of(), new Optimizer(CATALOG).optimize(Parser.parseSelect("SELECT * FROM customers")).rulesApplied());
    }

    // ------------------------------------------------------------------ differential testing

    private static final String[] FROMS = {
            "customers c",
            "orders o JOIN customers c ON o.customer_id = c.id",
            "orders o LEFT JOIN customers c ON o.customer_id = c.id",
            "orders o, customers c",
            "customers c LEFT JOIN orders o ON o.customer_id = c.id AND o.quantity > 1",
            "orders o JOIN customers c ON o.customer_id = c.id LEFT JOIN orders o2 ON o2.customer_id = c.id AND o2.id <> o.id",
            "customers c CROSS JOIN orders o LEFT JOIN customers c2 ON c2.city = c.city AND c2.id > c.id",
    };

    private static final String[] C = {"c.age > 30", "c.city IN ('Pune', 'Mumbai')", "c.premium", "c.age IS NULL",
            "c.name LIKE '%a%'", "NOT c.premium", "c.pincode BETWEEN 400000 AND 500000"};
    private static final String[] O = {"o.amount > 2000", "o.quantity >= 2", "o.id < 106", "o.product LIKE '%o%'"};
    private static final String[] BOTH = {"o.customer_id = c.id", "o.amount > c.age * 100", "o.customer_id <> c.id"};
    private static final String[] O2 = {"o2.id IS NULL", "o2.amount < o.amount", "o2.quantity = o.quantity"};
    private static final String[] C2 = {"c2.id IS NULL", "c2.age > c.age"};
    private static final String[] CONST = {"TRUE", "1 = 1", "2 * 3 > 7", "NULL", "1 + 1 = 2", "FALSE OR TRUE"};

    /** The same random query must give exactly the same rows, in the same order, with and without the optimizer. */
    @RepeatedTest(300)
    void optimizedResultsMatchUnoptimized(RepetitionInfo info) {
        Random r = new Random(info.getCurrentRepetition());
        String from = FROMS[r.nextInt(FROMS.length)];
        List<String> pool = new ArrayList<>(List.of(C));
        pool.addAll(List.of(CONST));
        if (from.contains(" o ")  || from.contains(" o,") || from.endsWith(" o")) {
            pool.addAll(List.of(O));
            pool.addAll(List.of(BOTH));
        }
        if (from.contains("o2")) {
            pool.addAll(List.of(O2));
        }
        if (from.contains("c2")) {
            pool.addAll(List.of(C2));
        }
        List<String> parts = new ArrayList<>();
        for (int i = 0, n = r.nextInt(4); i < n; i++) {
            String p = pool.get(r.nextInt(pool.size()));
            if (r.nextInt(4) == 0) {
                p = "(" + p + " OR " + pool.get(r.nextInt(pool.size())) + ")";
            }
            parts.add(p);
        }
        String where = parts.isEmpty() ? "" : " WHERE " + String.join(" AND ", parts);
        String sql;
        if (r.nextInt(3) == 0) {
            String[] having = {"", " HAVING COUNT(*) > 1", " HAVING c.city <> 'Thane'", " HAVING TRUE AND c.city LIKE '%e%'",
                    " HAVING c.city <> 'Pune' AND COUNT(*) >= 1"};
            sql = "SELECT c.city, COUNT(*) AS n, MAX(c.age) FROM " + from + where + " GROUP BY c.city"
                    + having[r.nextInt(having.length)];
        } else {
            String[] select = {"*", "c.name", "c.id, c.city", "c.age + 1 * 2 AS a, c.name"};
            sql = "SELECT " + select[r.nextInt(select.length)] + " FROM " + from + where;
        }
        assertEquals(outcome(plain, sql), outcome(optimized, sql), sql);
    }

    private static Object outcome(QueryEngine engine, String sql) {
        try {
            QueryResult result = engine.execute(sql);
            return List.of(result.columns(), rows(result));
        } catch (RuntimeException e) {
            return e.getClass().getSimpleName() + ": " + e.getMessage();
        }
    }
}
