package com.minisql.exec;

import com.minisql.ast.Select;
import com.minisql.catalog.CsvCatalog;
import com.minisql.error.CatalogException;
import com.minisql.error.QueryException;
import com.minisql.parser.Parser;
import com.minisql.types.DataType;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** End-to-end queries over the sample CSV files in data/. */
class QueryEngineTest {

    private final QueryEngine engine = new QueryEngine(new CsvCatalog(Path.of("data")));

    private List<Object> column(String sql) {
        QueryResult r = engine.execute(sql);
        List<Object> values = new ArrayList<>();
        for (Object[] row : r.rows()) {
            values.add(row[0]);
        }
        return values;
    }

    @Test
    void selectWithWhere() {
        assertEquals(List.of("Diya Patel", "Kabir Rao", "Sharma, Ananya", "Ishaan Gupta", "Neha Kulkarni"),
                column("SELECT name FROM customers WHERE age > 30"));
    }

    @Test
    void rowsWithNullAgeMatchNeitherSideOfAComparison() {
        List<Object> over = column("SELECT name FROM customers WHERE age > 30");
        List<Object> notOver = column("SELECT name FROM customers WHERE NOT age > 30");
        assertEquals(7, over.size() + notOver.size(), "Rohan's age is NULL so he is in neither list");
        assertFalse(over.contains("Rohan Das"));
        assertFalse(notOver.contains("Rohan Das"));
        assertEquals(List.of("Rohan Das"), column("SELECT name FROM customers WHERE age IS NULL"));
    }

    @Test
    void combinedConditions() {
        assertEquals(List.of("Aarav Shah", "Sharma, Ananya"),
                column("SELECT name FROM customers WHERE city = 'Mumbai' AND premium"));
        assertEquals(List.of("Aarav Shah", "Diya Patel", "Sharma, Ananya", "Neha Kulkarni"),
                column("SELECT name FROM customers WHERE city = 'Mumbai' OR city = 'Pune'"));
    }

    @Test
    void nullBooleanColumnIsNotTrue() {
        assertFalse(column("SELECT name FROM customers WHERE premium").contains("Neha Kulkarni"));
        assertFalse(column("SELECT name FROM customers WHERE NOT premium").contains("Neha Kulkarni"));
    }

    @Test
    void computedColumns() {
        QueryResult r = engine.execute(
                "SELECT product, amount / quantity AS unit_price, UPPER(product) FROM orders WHERE quantity > 1");
        assertEquals(List.of("product", "unit_price", "UPPER(product)"), r.columns());
        assertEquals(List.of(DataType.TEXT, DataType.DOUBLE, DataType.TEXT), r.types());
        assertEquals(3, r.rowCount());
        assertEquals("USB-C hub", r.get(0, 0));
        assertEquals(1299.25, r.get(0, 1));
        assertEquals("USB-C HUB", r.get(0, 2));
    }

    @Test
    void starExpandsAllColumns() {
        QueryResult r = engine.execute("SELECT * FROM customers WHERE id = 1");
        assertEquals(List.of("id", "name", "city", "pincode", "age", "premium"), r.columns());
        assertArrayEquals(new Object[]{1L, "Aarav Shah", "Mumbai", 400001L, 29L, true}, r.rows().get(0));
    }

    @Test
    void aliasQualifiedColumnsAndStar() {
        QueryResult r = engine.execute("SELECT c.name, c.* FROM customers AS c WHERE c.id = 2");
        assertEquals(7, r.columns().size());
        assertEquals("Diya Patel", r.get(0, 0));
    }

    @Test
    void tableNameQualifier() {
        assertEquals(List.of("Pune"), column("SELECT customers.city FROM customers WHERE customers.id = 2"));
    }

    @Test
    void aliasHidesTheTableName() {
        QueryException e = assertThrows(QueryException.class,
                () -> engine.execute("SELECT customers.name FROM customers c"));
        assertEquals("Unknown table or alias 'customers'", e.getMessage());
    }

    @Test
    void unknownColumnAndTable() {
        assertEquals("Unknown column 'nme'",
                assertThrows(QueryException.class, () -> engine.execute("SELECT nme FROM customers")).getMessage());
        assertEquals("Unknown column 'c.nme'",
                assertThrows(QueryException.class, () -> engine.execute("SELECT c.nme FROM customers c")).getMessage());
        assertTrue(assertThrows(CatalogException.class, () -> engine.execute("SELECT * FROM custmers"))
                .getMessage().contains("(tables: customers, orders)"));
    }

    @Test
    void whereMustBeBoolean() {
        QueryException e = assertThrows(QueryException.class, () -> engine.execute("SELECT name FROM customers WHERE age"));
        assertEquals("WHERE needs BOOL but got INT", e.getMessage());
    }

    @Test
    void typeErrorIsReportedEvenWhenNoRowMatches() {
        assertThrows(QueryException.class, () -> engine.execute("SELECT name + 1 FROM customers WHERE FALSE"));
    }

    @Test
    void emptyResult() {
        QueryResult r = engine.execute("SELECT name FROM customers WHERE age > 100");
        assertEquals(0, r.rowCount());
        assertEquals(List.of("name"), r.columns());
    }

    @Test
    void unsupportedClausesSayso() {
        assertEquals("JOIN is not supported yet", assertThrows(QueryException.class,
                () -> engine.execute("SELECT * FROM orders o JOIN customers c ON o.customer_id = c.id")).getMessage());
        assertEquals("ORDER BY is not supported yet", assertThrows(QueryException.class,
                () -> engine.execute("SELECT name FROM customers ORDER BY name")).getMessage());
        assertEquals("GROUP BY is not supported yet", assertThrows(QueryException.class,
                () -> engine.execute("SELECT city FROM customers GROUP BY city")).getMessage());
    }

    @Test
    void operatorsStreamOneRowAtATime() {
        Operator plan = engine.plan((Select) Parser.parse("SELECT name FROM customers WHERE premium"));
        assertInstanceOf(Project.class, plan);
        plan.open();
        assertArrayEquals(new Object[]{"Aarav Shah"}, plan.next());
        assertArrayEquals(new Object[]{"Kabir Rao"}, plan.next());
        assertArrayEquals(new Object[]{"Sharma, Ananya"}, plan.next());
        assertNull(plan.next());
        assertNull(plan.next(), "stays exhausted");
        plan.close();
        plan.open();
        assertNotNull(plan.next(), "can be reopened");
        plan.close();
    }

    @Test
    void formatsAsTable() {
        String table = engine.execute("SELECT name, age FROM customers WHERE city = 'Pune'").format();
        assertEquals("""
                +---------------+-----+
                | name          | age |
                +---------------+-----+
                | Diya Patel    |  34 |
                | Neha Kulkarni |  31 |
                +---------------+-----+
                2 rows
                """, table);
        assertEquals("""
                +------+
                | name |
                +------+
                0 rows
                """, engine.execute("SELECT name FROM customers WHERE FALSE").format());
    }
}
