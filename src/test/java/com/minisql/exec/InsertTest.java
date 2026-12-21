package com.minisql.exec;

import com.minisql.catalog.Catalog;
import com.minisql.catalog.CsvCatalog;
import com.minisql.catalog.Table;
import com.minisql.error.CatalogException;
import com.minisql.error.QueryException;
import com.minisql.error.SqlSyntaxException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/** CREATE TABLE and INSERT against a copy of the sample data in a temporary folder. */
class InsertTest {

    @TempDir
    Path dir;

    private QueryEngine engine;

    @BeforeEach
    void copySampleData() throws IOException {
        for (String name : List.of("customers.csv", "orders.csv")) {
            Files.copy(Path.of("data", name), dir.resolve(name));
        }
        engine = new QueryEngine(new CsvCatalog(dir));
    }

    private String run(String sql) {
        QueryResult r = engine.execute(sql);
        assertEquals(List.of("result"), r.columns());
        return (String) r.get(0, 0);
    }

    private List<List<Object>> rows(String sql) {
        return engine.execute(sql).rows().stream().map(Arrays::asList).toList();
    }

    /** Reads through a new catalog, so the values come from the file and not from any cache. */
    private List<List<Object>> rowsFromDisk(String sql) {
        return new QueryEngine(new CsvCatalog(dir)).execute(sql).rows().stream().map(Arrays::asList).toList();
    }

    private static List<Object> row(Object... values) {
        return Arrays.asList(values);
    }

    private String file(String name) throws IOException {
        return Files.readString(dir.resolve(name));
    }

    private List<String> tmpFiles() throws IOException {
        try (Stream<Path> list = Files.list(dir)) {
            return list.map(p -> p.getFileName().toString()).filter(n -> n.endsWith(".tmp")).toList();
        }
    }

    @Test
    void createInsertAndSelect() throws IOException {
        assertEquals("Created table notes", run("CREATE TABLE notes (id int, body text, score double, done bool)"));
        assertEquals("id:int,body:text,score:double,done:bool\n", file("notes.csv"));
        assertEquals(List.of(), rows("SELECT * FROM notes"));

        assertEquals("Inserted 2 rows into notes",
                run("INSERT INTO notes VALUES (1, 'hi, there', 2, TRUE), (2, NULL, NULL, false)"));
        assertEquals("id:int,body:text,score:double,done:bool\n1,\"hi, there\",2.0,true\n2,,,false\n", file("notes.csv"));
        List<List<Object>> expected = List.of(row(1L, "hi, there", 2.0, true), row(2L, null, null, false));
        assertEquals(expected, rows("SELECT * FROM notes"));
        assertEquals(expected, rowsFromDisk("SELECT * FROM notes"));
        assertTrue(tmpFiles().isEmpty());
    }

    @Test
    void createTableErrors() {
        run("CREATE TABLE t (a int)");
        assertEquals("Table 't' already exists",
                assertThrows(CatalogException.class, () -> engine.execute("CREATE TABLE T (b text)")).getMessage());
        assertEquals("Table t already exists", run("CREATE TABLE IF NOT EXISTS t (b text)"));
        assertTrue(assertThrows(CatalogException.class, () -> engine.execute("CREATE TABLE \"../evil\" (a int)"))
                .getMessage().startsWith("Table name '../evil' cannot be used as a file name"));
        assertEquals("Unknown type 'blob' (use int, double, text or bool)",
                assertThrows(SqlSyntaxException.class, () -> engine.execute("CREATE TABLE u (a blob)")).reason());
        assertEquals("Column 'a' is listed more than once",
                assertThrows(SqlSyntaxException.class, () -> engine.execute("CREATE TABLE u (a int, A text)")).reason());
        assertEquals("Created table u", run("CREATE TABLE u (name varchar(40), price decimal(10, 2))"));
        assertEquals(List.of(com.minisql.types.DataType.TEXT, com.minisql.types.DataType.DOUBLE),
                engine.execute("SELECT * FROM u").types());
    }

    @Test
    void insertIntoSomeColumns() {
        assertEquals("Inserted 1 row into customers", run("INSERT INTO customers (name, id) VALUES ('Zoya Khan', 9)"));
        assertEquals(List.of(row(9L, "Zoya Khan", null, null, null, null)), rowsFromDisk("SELECT * FROM customers WHERE id = 9"));
        // the rewritten file still holds the old rows and types
        assertEquals(List.of(row(9L)), rowsFromDisk("SELECT COUNT(*) FROM customers"));
        assertEquals(List.of(row("Sharma, Ananya", 400050L)), rowsFromDisk("SELECT name, pincode FROM customers WHERE id = 6"));
    }

    @Test
    void valuesCanBeExpressions() {
        run("CREATE TABLE t (a int, b text, c int)");
        run("INSERT INTO t VALUES (1 + 2, UPPER('x') || '!', (SELECT MAX(id) FROM customers))");
        assertEquals(List.of(row(3L, "X!", 8L)), rowsFromDisk("SELECT * FROM t"));
    }

    @Test
    void intWidensToDouble() {
        run("INSERT INTO orders (id, customer_id, amount) VALUES (111, 1, 500)");
        assertEquals(List.of(row(500.0)), rowsFromDisk("SELECT amount FROM orders WHERE id = 111"));
    }

    @Test
    void typeAndShapeErrorsLeaveTheFileUnchanged() throws IOException {
        String before = file("customers.csv");
        assertEquals("Column 'id' is INT, but the value 'x' is TEXT",
                assertThrows(QueryException.class, () -> engine.execute("INSERT INTO customers (id) VALUES ('x')")).getMessage());
        assertEquals("Column 'age' is INT, but the value 2.5 is DOUBLE",
                assertThrows(QueryException.class, () -> engine.execute("INSERT INTO customers (id, age) VALUES (9, 2.5)")).getMessage());
        assertEquals("INSERT INTO customers expects 2 values per row but a row of VALUES has 1",
                assertThrows(QueryException.class, () -> engine.execute("INSERT INTO customers (id, name) VALUES (9)")).getMessage());
        assertEquals("INSERT INTO customers expects 6 values per row but a row of VALUES has 2",
                assertThrows(QueryException.class, () -> engine.execute("INSERT INTO customers VALUES (9, 'x')")).getMessage());
        assertTrue(assertThrows(QueryException.class, () -> engine.execute("INSERT INTO customers (id, nope) VALUES (9, 1)"))
                .getMessage().startsWith("Table customers has no column 'nope' (columns: id, name, city"));
        assertTrue(assertThrows(SqlSyntaxException.class, () -> engine.execute("INSERT INTO customers (id) VALUES (9), (10, 11)"))
                .reason().startsWith("Every row of VALUES must have the same number of values"));
        assertThrows(CatalogException.class, () -> engine.execute("INSERT INTO nope VALUES (1)"));
        assertEquals(before, file("customers.csv"));
    }

    @Test
    void anErrorInAnyRowInsertsNothing() throws IOException {
        String before = file("orders.csv");
        assertThrows(RuntimeException.class,
                () -> engine.execute("INSERT INTO orders (id, quantity) VALUES (111, 1), (112, 1 / 0)"));
        assertEquals(before, file("orders.csv"));
        assertEquals(List.of(row(10L)), rows("SELECT COUNT(*) FROM orders"));
        assertTrue(tmpFiles().isEmpty());
    }

    @Test
    void insertSelect() {
        run("CREATE TABLE big (order_id int, amount double)");
        assertEquals("Inserted 3 rows into big", run("INSERT INTO big SELECT id, amount FROM orders WHERE amount > 4000"));
        assertEquals("Inserted 0 rows into big", run("INSERT INTO big SELECT id, amount FROM orders WHERE amount > 1e9"));
        assertEquals(List.of(row(101L, 4499.0), row(104L, 18999.0), row(107L, 12990.0)),
                rowsFromDisk("SELECT * FROM big ORDER BY order_id"));
        assertEquals("INSERT INTO big expects 2 columns but the query returns 1",
                assertThrows(QueryException.class, () -> engine.execute("INSERT INTO big SELECT id FROM orders")).getMessage());
        assertEquals("Column 'amount' is DOUBLE, but the query gives TEXT for it",
                assertThrows(QueryException.class, () -> engine.execute("INSERT INTO big SELECT id, product FROM orders")).getMessage());
    }

    @Test
    void insertSelectFromTheSameTableReadsTheOldRowsOnly() {
        run("INSERT INTO orders SELECT * FROM orders");
        assertEquals(List.of(row(20L, 104855.0)), rowsFromDisk("SELECT COUNT(*), SUM(amount) FROM orders"));
    }

    @Test
    void awkwardTextSurvivesTheFile() {
        run("CREATE TABLE t (id int, s text)");
        run("INSERT INTO t VALUES (1, ''), (2, ' padded '), (3, 'say \"hi\", ok'), (4, 'two' || '\n' || 'lines'), (5, NULL), (6, '007')");
        assertEquals(List.of(row(1L, ""), row(2L, " padded "), row(3L, "say \"hi\", ok"), row(4L, "two\nlines"),
                        row(5L, null), row(6L, "007")),
                rowsFromDisk("SELECT * FROM t ORDER BY id"));
    }

    @Test
    void typedHeaderKeepsTypesStable() throws IOException {
        // all values look like numbers, but the column was declared text
        run("CREATE TABLE codes (code text)");
        run("INSERT INTO codes VALUES ('12'), ('34')");
        assertEquals("code:text\n12\n34\n", file("codes.csv"));
        assertEquals(List.of(com.minisql.types.DataType.TEXT),
                new QueryEngine(new CsvCatalog(dir)).execute("SELECT code FROM codes").types());
    }

    @Test
    void oneColumnTablesCannotHoldNull() {
        run("CREATE TABLE one (a int)");
        assertTrue(assertThrows(CatalogException.class, () -> engine.execute("INSERT INTO one VALUES (NULL)"))
                .getMessage().contains("cannot store NULL"));
    }

    @Test
    void readOnlyCatalogs() {
        Catalog readOnly = new Catalog() {
            @Override
            public Table table(String name) {
                throw new CatalogException("no tables");
            }

            @Override
            public List<String> tableNames() {
                return List.of();
            }
        };
        assertEquals("This catalog is read-only, so CREATE TABLE is not possible",
                assertThrows(CatalogException.class, () -> new QueryEngine(readOnly).execute("CREATE TABLE t (a int)")).getMessage());
    }
}
