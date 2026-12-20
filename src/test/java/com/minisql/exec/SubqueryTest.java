package com.minisql.exec;

import com.minisql.catalog.CsvCatalog;
import com.minisql.error.CatalogException;
import com.minisql.error.QueryException;
import com.minisql.error.SqlSyntaxException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Uncorrelated subqueries (IN, EXISTS, scalar) and WITH queries over the sample data. */
class SubqueryTest {

    private final CsvCatalog catalog = new CsvCatalog(Path.of("data"));
    private final QueryEngine engine = new QueryEngine(catalog);

    private List<List<Object>> rows(String sql) {
        return engine.execute(sql).rows().stream().map(r -> Arrays.asList(r)).toList();
    }

    private List<Object> column(String sql) {
        return engine.execute(sql).rows().stream().map(r -> r[0]).toList();
    }

    private String fails(String sql) {
        return assertThrows(QueryException.class, () -> engine.execute(sql)).getMessage();
    }

    private static List<Object> row(Object... values) {
        return Arrays.asList(values);
    }

    // ---- IN (SELECT ...) ----

    @Test
    void inSubquery() {
        assertEquals(List.of("Aarav Shah", "Diya Patel", "Kabir Rao", "Meera Iyer", "Sharma, Ananya", "Ishaan Gupta"),
                column("SELECT name FROM customers WHERE id IN (SELECT customer_id FROM orders) ORDER BY id"));
        assertEquals(List.of("Rohan Das", "Neha Kulkarni"),
                column("SELECT name FROM customers WHERE id NOT IN (SELECT customer_id FROM orders) ORDER BY id"));
    }

    @Test
    void inSubqueryFollowsNullRules() {
        // ages are 29, 34, 41, 23, NULL, 37, 52, 31
        assertEquals(List.of(row(true, null, false, null)),
                rows("SELECT 29 IN (SELECT age FROM customers), 30 IN (SELECT age FROM customers), "
                        + "29 NOT IN (SELECT age FROM customers), 30 NOT IN (SELECT age FROM customers)"));
        // the NULL in the subquery makes every NOT IN unknown, so nothing passes the filter
        assertEquals(List.of(), rows("SELECT id FROM customers WHERE id NOT IN (SELECT age FROM customers)"));
    }

    @Test
    void inOverAnEmptySubqueryIsFalseEvenForNull() {
        assertEquals(List.of(row(false, true)),
                rows("SELECT age IN (SELECT id FROM customers WHERE id > 100), "
                        + "age NOT IN (SELECT id FROM customers WHERE id > 100) FROM customers WHERE id = 5"));
    }

    @Test
    void inSubqueryMustReturnOneColumn() {
        assertEquals("A subquery after IN must return one column, but this one returns 2",
                fails("SELECT name FROM customers WHERE id IN (SELECT id, name FROM customers)"));
    }

    // ---- scalar subqueries ----

    @Test
    void scalarSubqueryInWhere() {
        assertEquals(List.of("Ishaan Gupta", "Kabir Rao", "Sharma, Ananya"),
                column("SELECT name FROM customers WHERE age > (SELECT AVG(age) FROM customers) ORDER BY name"));
    }

    @Test
    void scalarSubqueryAsAValue() {
        assertEquals(List.of(row(18999.0, 10L)),
                rows("SELECT (SELECT MAX(amount) FROM orders), (SELECT COUNT(*) FROM orders)"));
        assertEquals(List.of(row("Kabir Rao", 18999.0)),
                rows("SELECT name, (SELECT MAX(amount) FROM orders) AS top FROM customers WHERE id = 3"));
    }

    @Test
    void scalarSubqueryWithNoRowsIsNull() {
        assertEquals(List.of(row((Object) null)), rows("SELECT (SELECT id FROM customers WHERE id > 100)"));
    }

    @Test
    void scalarSubqueryErrors() {
        assertEquals("A subquery used as a value returned more than one row",
                fails("SELECT (SELECT id FROM customers)"));
        assertTrue(fails("SELECT (SELECT id, name FROM customers WHERE id = 1)").contains("one column"));
    }

    @Test
    void subqueryRunsOnlyOnce() {
        QueryResult r = engine.execute(
                "EXPLAIN ANALYZE SELECT name FROM customers WHERE age > (SELECT AVG(age) FROM customers)");
        assertTrue(r.rows().size() > 0);
        assertEquals(List.of("Ishaan Gupta", "Kabir Rao", "Sharma, Ananya"),
                column("SELECT name FROM customers WHERE age > (SELECT AVG(age) FROM customers) "
                        + "AND age > (SELECT AVG(age) FROM customers) ORDER BY name"));
    }

    // ---- EXISTS ----

    @Test
    void exists() {
        assertEquals(List.of(row(true, true, false)),
                rows("SELECT EXISTS (SELECT 1 FROM orders WHERE amount > 10000), "
                        + "NOT EXISTS (SELECT 1 FROM orders WHERE amount > 50000), "
                        + "EXISTS (SELECT 1 FROM customers WHERE id > 100)"));
        assertEquals(8, rows("SELECT id FROM customers WHERE EXISTS (SELECT * FROM orders)").size());
    }

    // ---- correlated subqueries are rejected clearly ----

    @Test
    void correlatedSubqueriesAreRejected() {
        assertEquals("Correlated subqueries are not supported yet: the subquery uses c.id from the outer query",
                fails("SELECT name FROM customers c WHERE EXISTS "
                        + "(SELECT 1 FROM orders o WHERE o.customer_id = c.id)"));
        assertTrue(fails("SELECT name FROM customers WHERE age > (SELECT AVG(amount) FROM orders WHERE quantity = pincode)")
                .startsWith("Correlated subqueries are not supported yet"));
    }

    @Test
    void unknownColumnsInsideASubqueryStayUnknown() {
        assertTrue(fails("SELECT name FROM customers WHERE id IN (SELECT nope FROM orders)")
                .startsWith("Unknown column"));
    }

    // ---- WITH ----

    @Test
    void cteInAJoin() {
        assertEquals(List.of(row("Kabir Rao", 18999.0), row("Kabir Rao", 12990.0), row("Aarav Shah", 4499.0)),
                rows("""
                        WITH big AS (SELECT customer_id, amount FROM orders WHERE amount > 4000)
                        SELECT c.name, b.amount FROM big b JOIN customers c ON b.customer_id = c.id
                        ORDER BY b.amount DESC"""));
    }

    @Test
    void cteUsedTwice() {
        assertEquals(List.of(row(2L, 8L)),
                rows("WITH p AS (SELECT id FROM customers WHERE city = 'Pune') "
                        + "SELECT a.id, b.id FROM p a JOIN p b ON a.id < b.id"));
    }

    @Test
    void chainedCtes() {
        assertEquals(List.of(row(5L)),
                rows("WITH a AS (SELECT id FROM customers WHERE age > 30), b AS (SELECT COUNT(*) AS n FROM a) "
                        + "SELECT n FROM b"));
    }

    @Test
    void laterCtesAreNotVisibleToEarlierOnes() {
        String message = assertThrows(CatalogException.class,
                () -> engine.execute("WITH a AS (SELECT x FROM b), b AS (SELECT 1 AS x) SELECT * FROM a")).getMessage();
        assertTrue(message.startsWith("Table 'b' not found"), message);
    }

    @Test
    void cteShadowsATable() {
        assertEquals(List.of(row(1L)), rows("WITH orders AS (SELECT 1 AS x) SELECT x FROM orders"));
    }

    @Test
    void ctesAreVisibleInsideSubqueries() {
        assertEquals(List.of(row(5L)),
                rows("WITH vip AS (SELECT id FROM customers WHERE premium) "
                        + "SELECT COUNT(*) FROM orders WHERE customer_id IN (SELECT id FROM vip)"));
    }

    @Test
    void cteColumnNamesAndTypes() {
        QueryResult r = engine.execute(
                "WITH t AS (SELECT name AS who, age + 1 AS next FROM customers WHERE id = 1) SELECT t.who, next FROM t");
        assertEquals(List.of("who", "next"), r.columns());
        assertEquals(List.of(row("Aarav Shah", 30L)), r.rows().stream().map(x -> Arrays.asList(x)).toList());
    }

    @Test
    void duplicateCteNamesAreASyntaxError() {
        assertEquals("WITH query name 'a' is used more than once",
                assertThrows(SqlSyntaxException.class,
                        () -> engine.execute("WITH a AS (SELECT 1), A AS (SELECT 2) SELECT * FROM a")).reason());
    }

    @Test
    void explainShowsCteScanAndDoesNotRunSubqueries() {
        List<String> plan = column("EXPLAIN WITH p AS (SELECT id FROM customers) SELECT id FROM p").stream()
                .map(String.class::cast).toList();
        assertTrue(plan.stream().anyMatch(l -> l.contains("CteScan(p)")), plan.toString());
        assertTrue(plan.stream().anyMatch(l -> l.contains("TableScan(customers")), plan.toString());
        // this subquery would fail when run, but EXPLAIN only plans it
        assertDoesNotThrow(() -> engine.execute("EXPLAIN SELECT (SELECT id FROM customers)"));
    }

    // ---- optimizer on and off agree ----

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT name FROM customers WHERE id IN (SELECT customer_id FROM orders WHERE amount > 2000) ORDER BY id",
            "SELECT c.name, o.amount FROM customers c JOIN orders o ON c.id = o.customer_id "
                    + "WHERE o.amount > (SELECT AVG(amount) FROM orders) AND 1 = 1 ORDER BY o.id",
            "WITH t AS (SELECT city, COUNT(*) AS n FROM customers GROUP BY city) "
                    + "SELECT city FROM t WHERE n > 1 AND city IN (SELECT city FROM customers WHERE premium) ORDER BY city",
            "WITH a AS (SELECT * FROM orders), b AS (SELECT customer_id, SUM(amount) AS s FROM a GROUP BY customer_id) "
                    + "SELECT c.name, b.s FROM b LEFT JOIN customers c ON b.customer_id = c.id WHERE b.s > 1000 ORDER BY b.s",
            "SELECT id FROM customers WHERE NOT EXISTS (SELECT 1 FROM orders WHERE 1 = 0) AND age NOT IN (SELECT quantity FROM orders) ORDER BY id"
    })
    void optimizerDoesNotChangeResults(String sql) {
        QueryEngine plain = new QueryEngine(catalog, false);
        assertEquals(plain.execute(sql).rows().stream().map(Arrays::asList).toList(), rows(sql));
        assertFalse(rows(sql).isEmpty(), sql);
    }
}
