package com.minisql.exec;

import com.minisql.ast.Explain;
import com.minisql.catalog.CsvCatalog;
import com.minisql.error.SqlSyntaxException;
import com.minisql.parser.Parser;
import com.minisql.types.DataType;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

class ExplainTest {

    private final QueryEngine engine = new QueryEngine(new CsvCatalog(Path.of("data")), false);

    private List<String> explain(String sql) {
        QueryResult r = engine.execute(sql);
        assertEquals(List.of("plan"), r.columns());
        assertEquals(List.of(DataType.TEXT), r.types());
        return r.rows().stream().map(row -> (String) row[0]).toList();
    }

    @Test
    void parsesExplainAndAnalyze() {
        Explain e = (Explain) Parser.parse("explain select 1");
        assertFalse(e.analyze());
        assertTrue(((Explain) Parser.parse("EXPLAIN Analyze SELECT 1")).analyze());
        assertEquals("Expected SELECT after EXPLAIN but found end of input",
                assertThrows(SqlSyntaxException.class, () -> Parser.parse("EXPLAIN")).reason());
        assertEquals("Expected SELECT after EXPLAIN ANALYZE but found 'FROM'",
                assertThrows(SqlSyntaxException.class, () -> Parser.parse("EXPLAIN ANALYZE FROM t")).reason());
        assertThrows(IllegalArgumentException.class, () -> Parser.parseSelect("EXPLAIN SELECT 1"));
    }

    @Test
    void fullPlanTree() {
        assertEquals(List.of(
                        "Limit(3)",
                        "└─ Sort(total DESC; top 3)",
                        "   └─ Project(city, total)",
                        "      └─ Filter(COUNT(*) > 1)",
                        "         └─ HashAggregate(group by c.city; SUM(o.amount), COUNT(*))",
                        "            └─ Filter(o.quantity >= 1)",
                        "               └─ HashJoin(INNER, o.customer_id = c.id)",
                        "                  ├─ TableScan(orders AS o)",
                        "                  └─ TableScan(customers AS c)"),
                explain("""
                        EXPLAIN SELECT c.city, SUM(o.amount) AS total
                        FROM orders o JOIN customers c ON o.customer_id = c.id
                        WHERE o.quantity >= 1
                        GROUP BY c.city HAVING COUNT(*) > 1
                        ORDER BY total DESC LIMIT 3"""));
    }

    @Test
    void branchesAreDrawnWithContinuationLines() {
        assertEquals(List.of(
                        "Distinct",
                        "└─ Project(id)",
                        "   └─ NestedLoopJoin(CROSS)",
                        "      ├─ HashJoin(LEFT, o.customer_id = c.id, residual: c.premium)",
                        "      │  ├─ TableScan(orders AS o)",
                        "      │  └─ TableScan(customers AS c)",
                        "      └─ TableScan(customers AS d)"),
                explain("""
                        EXPLAIN SELECT DISTINCT o.id
                        FROM orders o LEFT JOIN customers c ON o.customer_id = c.id AND c.premium, customers d"""));
    }

    @Test
    void hiddenSortColumnsShowInThePlan() {
        assertEquals(List.of(
                        "Project(name)",
                        "└─ Limit(2 OFFSET 1)",
                        "   └─ Sort(pincode; top 3)",
                        "      └─ Project(name, pincode)",
                        "         └─ Filter(age > 30)",
                        "            └─ TableScan(customers)"),
                explain("EXPLAIN SELECT name FROM customers WHERE age > 30 ORDER BY pincode LIMIT 2 OFFSET 1"));
    }

    @Test
    void smallPlans() {
        assertEquals(List.of("Project(two)", "└─ SingleRow"), explain("EXPLAIN SELECT 1 + 1 AS two"));
        assertEquals(List.of("Limit(OFFSET 5)", "└─ Project(name)", "   └─ TableScan(customers)"),
                explain("EXPLAIN SELECT name FROM customers OFFSET 5"));
        assertEquals(List.of("Project(COUNT(*))", "└─ HashAggregate(COUNT(*))", "   └─ TableScan(customers)"),
                explain("EXPLAIN SELECT COUNT(*) FROM customers"));
    }

    @Test
    void explainDoesNotRunTheQuery() {
        // Division by zero would fail at run time; EXPLAIN only plans.
        assertEquals("Project(x)", explain("EXPLAIN SELECT 1 / 0 AS x FROM customers").get(0));
    }

    @Test
    void explainStillChecksTheQuery() {
        assertThrows(com.minisql.error.QueryException.class, () -> engine.execute("EXPLAIN SELECT nope FROM customers"));
    }

    private static final Pattern STATS = Pattern.compile("^(.*)  \\[rows=(\\d+), time=\\d+\\.\\d{3} ms]$");

    @Test
    void analyzeCountsRowsPerOperator() {
        List<String> lines = explain("EXPLAIN ANALYZE SELECT name FROM customers WHERE age > 30 ORDER BY pincode LIMIT 2 OFFSET 1");
        List<String> expected = List.of(
                "Project(name)|2",
                "└─ Limit(2 OFFSET 1)|2",
                "   └─ Sort(pincode; top 3)|3",
                "      └─ Project(name, pincode)|5",
                "         └─ Filter(age > 30)|5",
                "            └─ TableScan(customers)|8");
        assertEquals(expected.size(), lines.size());
        for (int i = 0; i < lines.size(); i++) {
            Matcher m = STATS.matcher(lines.get(i));
            assertTrue(m.matches(), lines.get(i));
            assertEquals(expected.get(i), m.group(1) + "|" + m.group(2));
        }
    }

    @Test
    void analyzeShowsWorkOnBothJoinInputs() {
        List<String> lines = explain("""
                EXPLAIN ANALYZE SELECT c.name FROM orders o JOIN customers c ON o.customer_id = c.id""");
        assertTrue(lines.get(1).matches("└─ HashJoin\\(INNER, o.customer_id = c.id\\)  \\[rows=9, .*"), lines.get(1));
        assertTrue(lines.get(2).matches("   ├─ TableScan\\(orders AS o\\)  \\[rows=10, .*"), lines.get(2));
        assertTrue(lines.get(3).matches("   └─ TableScan\\(customers AS c\\)  \\[rows=8, .*"), lines.get(3));
    }

    @Test
    void analyzeRunsTheQuery() {
        assertThrows(com.minisql.error.QueryException.class,
                () -> engine.execute("EXPLAIN ANALYZE SELECT 1 / 0 AS x FROM customers"));
    }
}
