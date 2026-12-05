package com.minisql.catalog;

import com.minisql.error.CatalogException;
import com.minisql.types.DataType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CsvCatalogTest {

    @TempDir
    Path dir;

    @Test
    void listsCsvFilesAsTables() throws IOException {
        Files.writeString(dir.resolve("Users.csv"), "id\n1\n");
        Files.writeString(dir.resolve("orders.CSV"), "id\n1\n");
        Files.writeString(dir.resolve("notes.txt"), "not a table");
        Files.createDirectory(dir.resolve("folder.csv"));
        assertEquals(List.of("orders", "users"), new CsvCatalog(dir).tableNames());
    }

    @Test
    void loadsTableCaseInsensitively() throws IOException {
        Files.writeString(dir.resolve("users.csv"), "id,name\n1,Asha\n2,Ravi\n");
        CsvCatalog catalog = new CsvCatalog(dir);
        Table t = catalog.table("users");
        assertEquals("users", t.name());
        assertEquals(2, t.rowCount());
        assertSame(t, catalog.table("USERS"), "second lookup is cached");
    }

    @Test
    void reloadsWhenFileChanges() throws IOException {
        Path file = dir.resolve("t.csv");
        Files.writeString(file, "x\n1\n");
        CsvCatalog catalog = new CsvCatalog(dir);
        assertEquals(1, catalog.table("t").rowCount());
        Files.writeString(file, "x\n1\n2\n3\n");
        Files.setLastModifiedTime(file, FileTime.fromMillis(System.currentTimeMillis() + 5_000));
        assertEquals(3, catalog.table("t").rowCount());
    }

    @Test
    void unknownTableListsWhatExists() throws IOException {
        Files.writeString(dir.resolve("a.csv"), "x\n1\n");
        Files.writeString(dir.resolve("b.csv"), "x\n1\n");
        CatalogException e = assertThrows(CatalogException.class, () -> new CsvCatalog(dir).table("c"));
        assertTrue(e.getMessage().endsWith("(tables: a, b)"), e.getMessage());
    }

    @Test
    void emptyFolder() {
        CatalogException e = assertThrows(CatalogException.class, () -> new CsvCatalog(dir).table("x"));
        assertTrue(e.getMessage().contains("has no .csv files"));
    }

    @Test
    void pathTraversalCannotEscapeTheFolder() throws IOException {
        Path inner = Files.createDirectory(dir.resolve("data"));
        Files.writeString(dir.resolve("secret.csv"), "pw\nhunter2\n");
        CsvCatalog catalog = new CsvCatalog(inner);
        assertThrows(CatalogException.class, () -> catalog.table("../secret"));
        assertThrows(CatalogException.class, () -> catalog.table(dir.resolve("secret").toString()));
    }

    @Test
    void missingFolder() {
        assertThrows(CatalogException.class, () -> new CsvCatalog(dir.resolve("nope")));
    }

    @Test
    void sampleDataLoads() {
        CsvCatalog catalog = new CsvCatalog(Path.of("data"));
        assertEquals(List.of("customers", "orders"), catalog.tableNames());
        Table customers = catalog.table("customers");
        assertEquals("(id INT, name TEXT, city TEXT, pincode INT, age INT, premium BOOL)", customers.schema().toString());
        assertEquals(8, customers.rowCount());
        assertEquals("Sharma, Ananya", customers.rows().get(5)[1]);
        assertNull(customers.rows().get(4)[4], "missing age is NULL");
        Table orders = catalog.table("orders");
        assertEquals(DataType.DOUBLE, orders.schema().column(orders.schema().indexOf("amount")).type());
        assertEquals(DataType.TEXT, orders.schema().column(orders.schema().indexOf("ordered_on")).type());
        assertEquals("27\" monitor", orders.rows().get(3)[2]);
    }
}
