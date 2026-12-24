package com.minisql.shell;

import com.minisql.catalog.Catalog;
import com.minisql.catalog.Column;
import com.minisql.catalog.CsvCatalog;
import com.minisql.catalog.Table;
import com.minisql.error.SqlSyntaxException;
import com.minisql.exec.QueryEngine;
import com.minisql.exec.QueryResult;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

/**
 * Interactive SQL shell over a folder of CSV files:
 * <pre>
 *   java -jar target/minisql.jar [data-folder]
 * </pre>
 * Statements end with {@code ;} and may span several lines. Lines starting with {@code .} are
 * shell commands such as {@code .tables}; {@code .help} lists them. Input can also be piped in:
 * {@code java -jar target/minisql.jar data < script.sql}.
 */
public final class Shell {

    static final String PROMPT = "minisql> ";
    static final String CONTINUE = "      -> ";

    private final Catalog catalog;
    private final QueryEngine engine;
    private final PrintStream out;
    private final boolean interactive;
    private boolean timer;
    private boolean optimize = true;
    private QueryEngine plainEngine;
    private int errors;
    private boolean asciiTrees;

    public Shell(Catalog catalog, PrintStream out, boolean interactive) {
        this.catalog = catalog;
        this.engine = new QueryEngine(catalog);
        this.out = out;
        this.interactive = interactive;
    }

    public static void main(String[] args) throws IOException {
        if (args.length > 1 || (args.length == 1 && (args[0].equals("-h") || args[0].equals("--help")))) {
            System.out.println("Usage: java -jar minisql.jar [data-folder]   (default: data)");
            return;
        }
        Path folder = Path.of(args.length == 1 ? args[0] : "data");
        CsvCatalog catalog;
        try {
            catalog = new CsvCatalog(folder);
        } catch (RuntimeException e) {
            System.err.println(e.getMessage());
            System.exit(1);
            return;
        }
        boolean interactive = System.console() != null;
        Shell shell = new Shell(catalog, System.out, interactive);
        // terminals that cannot show the box-drawing characters of EXPLAIN get plain ASCII lines
        String encoding = System.getProperty("stdout.encoding", java.nio.charset.Charset.defaultCharset().name());
        try {
            shell.asciiTrees = !java.nio.charset.Charset.forName(encoding).newEncoder().canEncode("└─├│");
        } catch (RuntimeException unknownCharset) {
            shell.asciiTrees = true;
        }
        if (interactive) {
            System.out.println("minisql: a SQL engine over the CSV files in " + catalog.directory());
            System.out.println("End statements with ;  Type .help for commands, .quit to leave.");
        }
        int errors = shell.run(new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8)));
        // a piped script that had errors exits with status 1, like other SQL shells
        if (!interactive && errors > 0) {
            System.exit(1);
        }
    }

    /** Reads until end of input or {@code .quit}; returns how many statements failed. */
    public int run(BufferedReader in) throws IOException {
        StatementSplitter splitter = new StatementSplitter();
        while (true) {
            if (interactive) {
                out.print(splitter.hasPending() ? CONTINUE : PROMPT);
                out.flush();
            }
            String line = in.readLine();
            if (line == null) {
                String rest = splitter.flush();
                if (!rest.isEmpty()) {
                    execute(rest); // a last statement without a semicolon still runs
                }
                break;
            }
            if (!splitter.hasPending() && line.strip().startsWith(".")) {
                if (!command(line.strip())) {
                    break;
                }
                continue;
            }
            for (String sql : splitter.add(line)) {
                execute(sql);
            }
        }
        out.flush();
        return errors;
    }

    /** Runs one statement and prints its result or error. */
    void execute(String sql) {
        long start = System.nanoTime();
        try {
            QueryResult result = (optimize ? engine : plain()).execute(sql);
            if (result.columns().equals(List.of("result"))) {
                out.println(result.get(0, 0)); // CREATE TABLE / INSERT: just the message
            } else if (result.columns().equals(List.of("plan"))) {
                result.rows().forEach(r -> out.println(asciiTrees ? ascii((String) r[0]) : r[0]));
            } else {
                out.print(result.format());
            }
        } catch (SqlSyntaxException e) {
            errors++;
            out.println("Syntax error: " + e.getMessage());
        } catch (RuntimeException e) {
            errors++;
            out.println("Error: " + e.getMessage());
        }
        if (timer) {
            out.printf(Locale.ROOT, "Time: %.3f ms%n", (System.nanoTime() - start) / 1e6);
        }
    }

    /** {@code └─ Scan} becomes {@code `- Scan}, {@code ├─} becomes {@code |-} and {@code │} becomes {@code |}. */
    static String ascii(String planLine) {
        return planLine.replace("└─", "`-").replace("├─", "|-").replace('│', '|');
    }

    private QueryEngine plain() {
        if (plainEngine == null) {
            plainEngine = new QueryEngine(catalog, false);
        }
        return plainEngine;
    }

    /** Handles a dot command; returns false to leave the shell. */
    private boolean command(String line) {
        String[] parts = line.split("\\s+");
        String name = parts[0].toLowerCase(Locale.ROOT);
        switch (name) {
            case ".quit", ".exit" -> {
                return false;
            }
            case ".help" -> out.print("""
                    SQL statements end with ; and may span several lines.
                      SELECT ... / WITH ... SELECT ...   run a query
                      EXPLAIN [ANALYZE] SELECT ...       show the plan (ANALYZE also runs it)
                      CREATE TABLE t (a int, b text)     make t.csv
                      INSERT INTO t VALUES (...)         add rows
                    Commands:
                      .tables              list tables
                      .schema [table]      show columns and types
                      .timer on|off        show how long each statement takes
                      .optimizer on|off    turn the query optimizer on or off
                      .help                show this help
                      .quit                leave (or press Ctrl+D)
                    """);
            case ".tables" -> {
                List<String> names = catalog.tableNames();
                out.println(names.isEmpty() ? "(no tables)" : String.join("  ", names));
            }
            case ".schema" -> {
                try {
                    List<String> names = parts.length > 1 ? List.of(parts[1]) : catalog.tableNames();
                    for (String table : names) {
                        Table t = catalog.table(table);
                        out.println(t.name() + " (" + String.join(", ",
                                t.schema().columns().stream().map(Column::toString).toList()) + ")  -- "
                                + t.rowCount() + (t.rowCount() == 1 ? " row" : " rows"));
                    }
                } catch (RuntimeException e) {
                    errors++;
                    out.println("Error: " + e.getMessage());
                }
            }
            case ".timer" -> timer = onOff(parts, timer, ".timer");
            case ".optimizer" -> optimize = onOff(parts, optimize, ".optimizer");
            default -> {
                errors++;
                out.println("Unknown command " + parts[0] + ". Type .help for the list.");
            }
        }
        return true;
    }

    private boolean onOff(String[] parts, boolean current, String name) {
        if (parts.length == 2 && (parts[1].equalsIgnoreCase("on") || parts[1].equalsIgnoreCase("off"))) {
            boolean on = parts[1].equalsIgnoreCase("on");
            out.println(name.substring(1) + " is " + (on ? "on" : "off"));
            return on;
        }
        errors++;
        out.println("Usage: " + name + " on|off");
        return current;
    }
}
