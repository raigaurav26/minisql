package com.minisql.shell;

import com.minisql.catalog.CsvCatalog;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class ShellTest {

    private int errors;

    private String run(Path data, boolean interactive, String input) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(bytes, true, StandardCharsets.UTF_8);
        errors = new Shell(new CsvCatalog(data), out, interactive).run(new BufferedReader(new StringReader(input)));
        return bytes.toString(StandardCharsets.UTF_8);
    }

    private String run(String input) throws IOException {
        return run(Path.of("data"), false, input);
    }

    @Test
    void runsQueriesAndPrintsTables() throws IOException {
        assertEquals("""
                +---------------+-----+
                | name          | age |
                +---------------+-----+
                | Diya Patel    |  34 |
                | Neha Kulkarni |  31 |
                +---------------+-----+
                2 rows
                """, run("SELECT name, age\nFROM customers\nWHERE city = 'Pune';\n"));
        assertEquals(0, errors);
    }

    @Test
    void reportsErrorsAndKeepsGoing() throws IOException {
        String out = run("SELECT nope FROM customers;\nSELECT 1 +;\nSELECT COUNT(*) FROM orders;\n");
        assertTrue(out.startsWith("Error: Unknown column 'nope'"), out);
        assertTrue(out.contains("Syntax error: Expected an expression but found end of input at line 1, column 11\n"
                + "  SELECT 1 +\n            ^\n"), out);
        assertTrue(out.contains("| 10       |") || out.contains("|       10 |"), out);
        assertEquals(2, errors);
    }

    @Test
    void lastStatementNeedsNoSemicolon() throws IOException {
        assertTrue(run("SELECT 42").contains("| 42 |"));
    }

    @Test
    void tablesAndSchema() throws IOException {
        assertEquals("customers  orders\n", run(".tables\n"));
        assertEquals("orders (id INT, customer_id INT, product TEXT, quantity INT, amount DOUBLE, ordered_on TEXT)  -- 10 rows\n",
                run(".schema orders\n"));
        assertTrue(run(".schema nope\n").startsWith("Error: Table 'nope' not found"));
        assertEquals(1, errors);
    }

    @Test
    void explainPrintsThePlanLines() throws IOException {
        assertEquals("Project(name)\n└─ TableScan(customers; columns: name)\n", run("EXPLAIN SELECT name FROM customers;"));
    }

    @Test
    void createAndInsertPrintTheirMessage(@TempDir Path dir) throws IOException {
        String out = run(dir, false, """
                CREATE TABLE t (a int, b text);
                INSERT INTO t VALUES (1, 'x;y'), (2, NULL);
                SELECT COUNT(*) FROM t;
                """);
        assertTrue(out.startsWith("Created table t\nInserted 2 rows into t\n"), out);
        assertTrue(Files.readString(dir.resolve("t.csv")).contains("\n1,x;y\n"));
    }

    @Test
    void timerOptimizerAndQuit() throws IOException {
        String out = run(".timer on\nSELECT 1;\n.optimizer off\n.optimizer maybe\n.quit\nSELECT 2;\n");
        assertTrue(out.startsWith("timer is on\n"), out);
        assertTrue(out.matches("(?s).*Time: \\d+\\.\\d{3} ms\n.*"), out);
        assertTrue(out.contains("optimizer is off\nUsage: .optimizer on|off\n"), out);
        assertFalse(out.contains("| 2 |"), "nothing runs after .quit");
        assertEquals(1, errors);
    }

    @Test
    void unknownCommandsAndHelp() throws IOException {
        assertEquals("Unknown command .nope. Type .help for the list.\n", run(".nope\n"));
        assertTrue(run(".help\n").contains(".schema [table]"));
    }

    @Test
    void interactiveModeShowsPrompts() throws IOException {
        String out = run(Path.of("data"), true, "SELECT\n1;\n");
        assertTrue(out.startsWith(Shell.PROMPT + Shell.CONTINUE + "+---+"), out);
        assertTrue(out.endsWith(Shell.PROMPT));
    }

    @Test
    void asciiPlanTreesForTerminalsWithoutBoxCharacters() {
        assertEquals("   |- Filter(x)", Shell.ascii("   ├─ Filter(x)"));
        assertEquals("|  `- TableScan(t)", Shell.ascii("│  └─ TableScan(t)"));
    }
}
