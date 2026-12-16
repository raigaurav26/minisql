package com.minisql.exec;

import com.minisql.ast.Select;
import com.minisql.catalog.CsvCatalog;
import com.minisql.error.QueryException;
import com.minisql.parser.Parser;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.RepetitionInfo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

/** INNER, LEFT and CROSS joins, and the choice between hash join and nested-loop join. */
class JoinTest {

    private final QueryEngine engine = new QueryEngine(new CsvCatalog(Path.of("data")), false);

    private List<List<Object>> rows(String sql) {
        return rows(engine, sql);
    }

    private static List<List<Object>> rows(QueryEngine engine, String sql) {
        return engine.execute(sql).rows().stream().map(r -> Arrays.asList(r)).toList();
    }

    private List<Object> column(String sql) {
        return rows(sql).stream().map(r -> r.get(0)).toList();
    }

    private QueryException fails(String sql) {
        return assertThrows(QueryException.class, () -> engine.execute(sql));
    }

    private static List<Object> row(Object... values) {
        return Arrays.asList(values);
    }

    /** Descriptions of every operator in the plan, depth first. */
    private List<String> planOf(String sql) {
        List<String> out = new ArrayList<>();
        walk(engine.plan((Select) Parser.parse(sql)), out);
        return out;
    }

    private static void walk(Operator op, List<String> out) {
        out.add(op.describe());
        op.children().forEach(c -> walk(c, out));
    }

    @Test
    void innerJoinDropsOrdersWithoutACustomer() {
        List<List<Object>> r = rows("""
                SELECT o.id, c.name FROM orders o JOIN customers c ON o.customer_id = c.id""");
        assertEquals(9, r.size(), "order 109 belongs to customer 9, who does not exist");
        assertEquals(row(101L, "Aarav Shah"), r.get(0));
        assertEquals(row(104L, "Kabir Rao"), r.get(3));
        assertFalse(r.stream().anyMatch(x -> x.get(0).equals(109L)));
    }

    @Test
    void leftJoinKeepsUnmatchedRowsWithNulls() {
        List<List<Object>> r = rows("""
                SELECT o.id, c.name FROM orders o LEFT JOIN customers c ON o.customer_id = c.id""");
        assertEquals(10, r.size());
        assertEquals(row(109L, null), r.get(8));
    }

    @Test
    void customersWithoutOrders() {
        assertEquals(List.of("Rohan Das", "Neha Kulkarni"), column("""
                SELECT c.name FROM customers c LEFT OUTER JOIN orders o ON o.customer_id = c.id
                WHERE o.id IS NULL"""));
    }

    @Test
    void joinWithGroupByAndOrderBy() {
        assertEquals(List.of(
                        row("Bengaluru", 31989.0, 2L),
                        row("Mumbai", 10447.0, 3L),
                        row("Pune", 3897.5, 2L),
                        row("Chennai", 3897.0, 1L),
                        row("Thane", 1798.0, 1L)),
                rows("""
                        SELECT c.city, SUM(o.amount) AS total, COUNT(*)
                        FROM orders o
                        JOIN customers c ON o.customer_id = c.id
                        GROUP BY c.city
                        ORDER BY total DESC"""));
    }

    @Test
    void residualConditionInLeftJoinOnlyLimitsTheMatch() {
        List<List<Object>> r = rows("""
                SELECT o.id, c.name FROM orders o
                LEFT JOIN customers c ON o.customer_id = c.id AND c.premium""");
        assertEquals(10, r.size(), "a failed ON condition keeps the left row in a LEFT JOIN");
        assertEquals(List.of(101L, 103L, 104L, 105L, 107L),
                r.stream().filter(x -> x.get(1) != null).map(x -> x.get(0)).toList());
    }

    @Test
    void crossJoinAndCommaSyntax() {
        assertEquals(80, rows("SELECT * FROM orders CROSS JOIN customers").size());
        assertEquals(80, rows("SELECT * FROM orders, customers").size());
        assertEquals(9, rows("SELECT o.id FROM orders o, customers c WHERE o.customer_id = c.id").size());
    }

    @Test
    void selfJoinWithAliases() {
        assertEquals(List.of(row("Aarav Shah", "Sharma, Ananya"), row("Diya Patel", "Neha Kulkarni")),
                rows("""
                        SELECT a.name, b.name FROM customers a
                        JOIN customers b ON a.city = b.city AND a.id < b.id"""));
    }

    @Test
    void threeWayJoin() {
        assertEquals(6, rows("""
                SELECT o.id, o2.id FROM orders o
                JOIN customers c ON o.customer_id = c.id
                JOIN orders o2 ON o2.customer_id = c.id AND o2.id <> o.id""").size());
    }

    @Test
    void unqualifiedNamesWorkWhenUnique() {
        assertEquals(row("Mechanical keyboard", "Aarav Shah"),
                rows("SELECT product, name FROM orders o JOIN customers c ON customer_id = c.id").get(0));
    }

    @Test
    void starAndQualifiedStar() {
        QueryResult all = engine.execute("SELECT * FROM orders o JOIN customers c ON o.customer_id = c.id");
        assertEquals(12, all.columns().size());
        QueryResult some = engine.execute("SELECT c.* FROM orders o JOIN customers c ON o.customer_id = c.id");
        assertEquals(List.of("id", "name", "city", "pincode", "age", "premium"), some.columns());
    }

    @Test
    void planUsesHashJoinForEqualityAndNestedLoopOtherwise() {
        assertTrue(planOf("SELECT * FROM orders o JOIN customers c ON o.customer_id = c.id")
                .contains("HashJoin(INNER, o.customer_id = c.id)"));
        assertTrue(planOf("SELECT * FROM orders o JOIN customers c ON c.id = o.customer_id")
                .contains("HashJoin(INNER, o.customer_id = c.id)"), "either order of the two sides");
        assertTrue(planOf("SELECT * FROM orders o LEFT JOIN customers c ON o.customer_id = c.id AND c.premium")
                .contains("HashJoin(LEFT, o.customer_id = c.id, residual: c.premium)"));
        assertTrue(planOf("SELECT * FROM customers a JOIN customers b ON a.city = b.city AND a.age = b.age")
                .contains("HashJoin(INNER, a.city = b.city AND a.age = b.age)"));
        assertTrue(planOf("SELECT * FROM orders o JOIN customers c ON o.amount > c.age")
                .contains("NestedLoopJoin(INNER, o.amount > c.age)"));
        assertTrue(planOf("SELECT * FROM orders o JOIN customers c ON o.customer_id = c.id OR FALSE")
                .contains("NestedLoopJoin(INNER, (o.customer_id = c.id) OR FALSE)"), "OR is not split into keys");
        assertTrue(planOf("SELECT * FROM orders, customers").contains("NestedLoopJoin(CROSS)"));
        assertEquals(List.of("Project(id)", "HashJoin(INNER, o.customer_id = c.id)", "TableScan(orders AS o)", "TableScan(customers AS c)"),
                planOf("SELECT o.id FROM orders o JOIN customers c ON o.customer_id = c.id"));
    }

    @Test
    void joinErrors() {
        assertEquals("Column 'id' is ambiguous; qualify it with a table name",
                fails("SELECT id FROM orders o JOIN customers c ON o.customer_id = c.id").getMessage());
        assertEquals("Table name or alias 'c' is used more than once; give each table its own alias",
                fails("SELECT * FROM customers c JOIN orders c ON c.id = c.id").getMessage());
        assertEquals("Table name or alias 'customers' is used more than once; give each table its own alias",
                fails("SELECT * FROM customers, customers").getMessage());
        assertEquals("Cannot compare TEXT with INT using =",
                fails("SELECT * FROM orders o JOIN customers c ON o.product = c.id").getMessage());
        assertEquals("ON needs BOOL but got INT",
                fails("SELECT * FROM orders o JOIN customers c ON o.id").getMessage());
        assertEquals("Unknown column 'c.nope'",
                fails("SELECT * FROM orders o JOIN customers c ON o.customer_id = c.nope").getMessage());
        assertEquals("Aggregate functions are not allowed in ON",
                fails("SELECT * FROM orders o JOIN customers c ON COUNT(*) = 1").getMessage());
    }

    @Test
    void nullKeysNeverMatch(@TempDir Path dir) throws IOException {
        Files.writeString(dir.resolve("a.csv"), "id,k:int\n1,10\n2,\n3,30\n");
        Files.writeString(dir.resolve("b.csv"), "k:int,label\n10,ten\n,nothing\n");
        QueryEngine e = new QueryEngine(new CsvCatalog(dir), false);
        assertEquals(List.of(row(1L, "ten")), rows(e, "SELECT a.id, b.label FROM a JOIN b ON a.k = b.k"));
        assertEquals(List.of(row(1L, "ten"), row(2L, null), row(3L, null)),
                rows(e, "SELECT a.id, b.label FROM a LEFT JOIN b ON a.k = b.k"));
    }

    @Test
    void intAndDoubleKeysStillMatch(@TempDir Path dir) throws IOException {
        Files.writeString(dir.resolve("a.csv"), "x:int\n1\n2\n");
        Files.writeString(dir.resolve("b.csv"), "y:double\n1.0\n3.5\n");
        QueryEngine e = new QueryEngine(new CsvCatalog(dir), false);
        assertEquals(List.of(row(1L, 1.0)), rows(e, "SELECT * FROM a JOIN b ON a.x = b.y"));
    }

    /** Hash join and nested-loop join must agree on random data with duplicates and NULLs. */
    @RepeatedTest(50)
    void hashJoinMatchesNestedLoop(RepetitionInfo info, @TempDir Path dir) throws IOException {
        Random random = new Random(info.getCurrentRepetition());
        Files.writeString(dir.resolve("l.csv"), randomTable(random, "lid"));
        Files.writeString(dir.resolve("r.csv"), randomTable(random, "rid"));
        QueryEngine e = new QueryEngine(new CsvCatalog(dir), false);
        for (String type : List.of("JOIN", "LEFT JOIN")) {
            String hash = "SELECT l.lid, r.rid FROM l " + type + " r ON l.k = r.k AND l.v <= r.v";
            String loop = "SELECT l.lid, r.rid FROM l " + type + " r ON (l.k = r.k OR FALSE) AND l.v <= r.v";
            assertEquals(rows(e, loop), rows(e, hash), "seed " + info.getCurrentRepetition() + " " + type);
        }
    }

    private static String randomTable(Random random, String idColumn) {
        StringBuilder sb = new StringBuilder(idColumn + ",k:int,v:int\n");
        for (int i = 0, n = random.nextInt(20); i < n; i++) {
            sb.append(i).append(',')
                    .append(random.nextInt(5) == 0 ? "" : String.valueOf(random.nextInt(4))).append(',')
                    .append(random.nextInt(5) == 0 ? "" : String.valueOf(random.nextInt(10))).append('\n');
        }
        return sb.toString();
    }
}
