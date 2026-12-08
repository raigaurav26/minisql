package com.minisql.exec;

import com.minisql.catalog.CsvCatalog;
import com.minisql.catalog.Table;
import com.minisql.catalog.Catalog;
import com.minisql.error.QueryException;
import com.minisql.types.DataType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** GROUP BY, aggregate functions and HAVING over the sample data. */
class AggregateTest {

    private final QueryEngine engine = new QueryEngine(new CsvCatalog(Path.of("data")));

    private List<List<Object>> rows(String sql) {
        return engine.execute(sql).rows().stream().map(r -> Arrays.asList(r)).toList();
    }

    private QueryException fails(String sql) {
        return assertThrows(QueryException.class, () -> engine.execute(sql));
    }

    private static List<Object> row(Object... values) {
        return Arrays.asList(values);
    }

    @Test
    void wholeTableAggregates() {
        assertEquals(List.of(row(10L, 52427.5, 5242.75, 399.0, 18999.0, 14L)),
                rows("SELECT COUNT(*), SUM(amount), AVG(amount), MIN(amount), MAX(amount), SUM(quantity) FROM orders"));
    }

    @Test
    void countSkipsNulls() {
        assertEquals(List.of(row(8L, 7L, 7L, 6L)),
                rows("SELECT COUNT(*), COUNT(age), COUNT(premium), COUNT(DISTINCT city) FROM customers"));
    }

    @Test
    void minAndMaxWorkOnText() {
        assertEquals(List.of(row("Aarav Shah", "Thane")), rows("SELECT MIN(name), MAX(city) FROM customers"));
    }

    @Test
    void resultTypes() {
        QueryResult r = engine.execute("SELECT COUNT(*), SUM(quantity), SUM(amount), AVG(quantity), MIN(product) FROM orders");
        assertEquals(List.of(DataType.INT, DataType.INT, DataType.DOUBLE, DataType.DOUBLE, DataType.TEXT), r.types());
        assertEquals(List.of("COUNT(*)", "SUM(quantity)", "SUM(amount)", "AVG(quantity)", "MIN(product)"), r.columns());
    }

    @Test
    void groupByKeepsFirstSeenOrder() {
        assertEquals(List.of(
                        row("Mumbai", 2L, 33.0),
                        row("Pune", 2L, 32.5),
                        row("Bengaluru", 1L, 41.0),
                        row("Chennai", 1L, 23.0),
                        row("Kolkata", 1L, null),
                        row("Thane", 1L, 52.0)),
                rows("SELECT city, COUNT(*), AVG(age) FROM customers GROUP BY city"));
    }

    @Test
    void nullsFormOneGroup() {
        assertEquals(List.of(row(true, 3L), row(false, 4L), row(null, 1L)),
                rows("SELECT premium, COUNT(*) FROM customers GROUP BY premium"));
    }

    @Test
    void havingAndOrderBy() {
        assertEquals(List.of(row(3L, 31989.0), row(1L, 7698.0), row(2L, 3897.5)),
                rows("""
                        SELECT customer_id, SUM(amount) AS total
                        FROM orders
                        GROUP BY customer_id
                        HAVING COUNT(*) > 1
                        ORDER BY total DESC"""));
    }

    @Test
    void orderByAnAggregateThatIsNotSelected() {
        assertEquals(List.of(row(3L), row(1L), row(2L)),
                rows("SELECT customer_id FROM orders GROUP BY customer_id ORDER BY SUM(amount) DESC LIMIT 3"));
    }

    @Test
    void expressionsAroundAggregatesAndKeys() {
        assertEquals(List.of(row("MUMBAI", 4L, 66.0)),
                rows("SELECT UPPER(city), COUNT(*) * 2, ROUND(AVG(age) * 2, 1) FROM customers "
                        + "WHERE city = 'Mumbai' GROUP BY city"));
    }

    @Test
    void groupByExpressionAndPosition() {
        List<List<Object>> expected = List.of(row("young", 4L), row("older", 3L), row(null, 1L));
        String band = "CASE WHEN age < 35 THEN 'young' WHEN age >= 35 THEN 'older' END";
        assertEquals(expected, rows("SELECT " + band + ", COUNT(*) FROM customers GROUP BY " + band));
        assertEquals(expected, rows("SELECT " + band + " AS band, COUNT(*) FROM customers GROUP BY 1"));
    }

    @Test
    void qualifiedAndUnqualifiedNamesMatchTheSameKey() {
        assertEquals(6, rows("SELECT c.city, COUNT(*) FROM customers c GROUP BY city").size());
    }

    @Test
    void distinctAggregates() {
        assertEquals(List.of(row(4L, 30L)),
                rows("SELECT COUNT(DISTINCT customer_id % 5), SUM(DISTINCT quantity * 5) FROM orders"));
    }

    @Test
    void whereRunsBeforeGrouping() {
        assertEquals(List.of(row("Pune", 1L)),
                rows("SELECT city, COUNT(*) FROM customers WHERE age > 32 AND city = 'Pune' GROUP BY city"));
    }

    @Test
    void emptyInput() {
        assertEquals(List.of(row(0L, null, null, null)),
                rows("SELECT COUNT(*), SUM(age), AVG(age), MAX(name) FROM customers WHERE FALSE"),
                "no GROUP BY: one row even with no input");
        assertEquals(List.of(), rows("SELECT city, COUNT(*) FROM customers WHERE FALSE GROUP BY city"),
                "with GROUP BY: no groups, no rows");
    }

    @Test
    void havingWithoutGroupByIsOneGroup() {
        assertEquals(List.of(row(8L)), rows("SELECT COUNT(*) FROM customers HAVING COUNT(*) > 5"));
        assertEquals(List.of(), rows("SELECT COUNT(*) FROM customers HAVING COUNT(*) > 50"));
    }

    @Test
    void aggregateWithoutFrom() {
        assertEquals(List.of(row(1L, 5L)), rows("SELECT COUNT(*), MAX(5)"));
    }

    @Test
    void distinctAfterGrouping() {
        assertEquals(List.of(row(2L), row(1L)), rows("SELECT DISTINCT COUNT(*) FROM customers GROUP BY city"));
    }

    @Test
    void ungroupedColumnIsAnError() {
        assertEquals("Column 'name' must appear in GROUP BY or be used in an aggregate function",
                fails("SELECT city, name FROM customers GROUP BY city").getMessage());
        assertEquals("Column 'name' must appear in GROUP BY or be used in an aggregate function",
                fails("SELECT COUNT(*), name FROM customers").getMessage());
        assertEquals("Column 'age' must appear in GROUP BY or be used in an aggregate function",
                fails("SELECT city FROM customers GROUP BY city HAVING age > 1").getMessage());
        assertEquals("Column 'age' must appear in GROUP BY or be used in an aggregate function",
                fails("SELECT city FROM customers GROUP BY city ORDER BY age").getMessage());
    }

    @Test
    void misuseOfAggregates() {
        assertEquals("Aggregate functions are not allowed in WHERE; use HAVING",
                fails("SELECT city FROM customers WHERE COUNT(*) > 1").getMessage());
        assertEquals("Aggregate functions are not allowed in GROUP BY: COUNT(*)",
                fails("SELECT COUNT(*) FROM customers GROUP BY COUNT(*)").getMessage());
        assertEquals("Aggregate functions cannot be nested: SUM(COUNT(*))",
                fails("SELECT SUM(COUNT(*)) FROM customers").getMessage());
        assertEquals("SELECT * cannot be used with GROUP BY or aggregate functions",
                fails("SELECT * FROM customers GROUP BY city").getMessage());
        assertEquals("SUM needs a number but got TEXT", fails("SELECT SUM(name) FROM customers").getMessage());
        assertEquals("AVG needs a number but got BOOL", fails("SELECT AVG(premium) FROM customers").getMessage());
        assertEquals("MAX takes 1 argument but got 2", fails("SELECT MAX(age, id) FROM customers").getMessage());
        assertEquals("HAVING needs BOOL but got INT", fails("SELECT COUNT(*) FROM customers HAVING COUNT(*)").getMessage());
        assertEquals("GROUP BY position 3 is not in the select list (1 to 1)",
                fails("SELECT city FROM customers GROUP BY 3").getMessage());
        assertEquals("Unknown column 'nme'", fails("SELECT COUNT(*) FROM customers GROUP BY nme").getMessage());
        assertEquals("LIMIT must be a constant: Aggregate function COUNT is not allowed here",
                fails("SELECT city FROM customers LIMIT COUNT(*)").getMessage());
    }

    @Test
    void sumOverflowIsAnError(@TempDir Path dir) throws IOException {
        Files.writeString(dir.resolve("big.csv"), "n\n9223372036854775807\n1\n");
        QueryEngine e = new QueryEngine(new CsvCatalog(dir));
        assertEquals("Integer overflow in SUM",
                assertThrows(QueryException.class, () -> e.execute("SELECT SUM(n) FROM big")).getMessage());
    }

    @Test
    void doubleSumIsCompensated(@TempDir Path dir) throws IOException {
        StringBuilder csv = new StringBuilder("x\n");
        for (int i = 0; i < 10_000; i++) {
            csv.append("0.1\n");
        }
        Files.writeString(dir.resolve("t.csv"), csv);
        Object sum = new QueryEngine(new CsvCatalog(dir)).execute("SELECT SUM(x) FROM t").get(0, 0);
        assertEquals(1000.0, (Double) sum, 1e-9);
    }

    @Test
    void reportStyleQuery() {
        String table = engine.execute("""
                SELECT city, COUNT(*) AS customers, MAX(age) AS oldest
                FROM customers
                GROUP BY city
                HAVING COUNT(*) >= 2
                ORDER BY city""").format();
        assertEquals("""
                +--------+-----------+--------+
                | city   | customers | oldest |
                +--------+-----------+--------+
                | Mumbai |         2 |     37 |
                | Pune   |         2 |     34 |
                +--------+-----------+--------+
                2 rows
                """, table);
    }
}
