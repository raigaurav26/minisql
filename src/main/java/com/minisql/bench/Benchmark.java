package com.minisql.bench;

import com.minisql.catalog.CsvCatalog;
import com.minisql.csv.CsvWriter;
import com.minisql.exec.QueryEngine;
import com.minisql.exec.QueryResult;

import java.io.IOException;
import java.io.PrintStream;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/**
 * Generates a larger copy of the sample tables and times a set of queries, with the optimizer on
 * and off. Run it after {@code mvn package}:
 * <pre>
 *   java -cp target/minisql.jar com.minisql.bench.Benchmark [--customers N] [--orders N] [--runs N]
 * </pre>
 * Data is generated from a fixed seed, so every run uses the same tables. Each query runs twice to
 * warm up, then {@code runs} times; the median time is reported.
 */
public final class Benchmark {

    /** A query to time; {@code optimizerOff} false skips the unoptimized run when it would take far too long. */
    record Query(String name, String sql, boolean optimizerOff) {
    }

    /** Timings for one query; {@code offMillis} is negative when that run was skipped. */
    public record Result(String name, int rows, double onMillis, double offMillis) {
    }

    static final List<Query> QUERIES = List.of(
            new Query("Scan and filter",
                    "SELECT COUNT(*) FROM orders WHERE amount > 500 AND quantity >= 2", true),
            new Query("Group by, top 10",
                    "SELECT customer_id, SUM(amount) AS total FROM orders GROUP BY customer_id ORDER BY total DESC LIMIT 10", true),
            new Query("Hash join + group by",
                    "SELECT c.city, COUNT(*), AVG(o.amount) FROM orders o JOIN customers c ON o.customer_id = c.id GROUP BY c.city", true),
            new Query("Join, filters on both sides",
                    "SELECT o.id, c.name FROM orders o JOIN customers c ON o.customer_id = c.id WHERE c.age > 60 AND o.quantity = 1", true),
            new Query("Comma join (needs the optimizer)",
                    "SELECT COUNT(*) FROM orders o, customers c WHERE o.customer_id = c.id AND c.city = 'Pune'", false),
            new Query("NOT IN subquery",
                    "SELECT COUNT(*) FROM customers WHERE id NOT IN (SELECT customer_id FROM orders WHERE amount > 990)", true),
            new Query("Distinct + sort",
                    "SELECT DISTINCT product FROM orders ORDER BY product", true),
            new Query("Sort, top 100",
                    "SELECT id, amount FROM orders ORDER BY amount DESC, id LIMIT 100", true));

    private static final String[] CITIES = {"Mumbai", "Pune", "Thane", "Bengaluru", "Chennai", "Kolkata", "Delhi", "Nagpur"};
    private static final String[] PRODUCTS = {"Keyboard", "Mouse", "Monitor", "Webcam", "Headphones", "Desk lamp",
            "USB-C hub", "Laptop stand", "Mouse pad", "Monitor arm", "Speaker", "Microphone"};

    private Benchmark() {
    }

    public static void main(String[] args) throws IOException {
        int customers = 10_000;
        int orders = 200_000;
        int runs = 5;
        for (int i = 0; i < args.length; i++) {
            String value = i + 1 < args.length ? args[i + 1] : null;
            switch (args[i]) {
                case "--customers" -> customers = Integer.parseInt(value);
                case "--orders" -> orders = Integer.parseInt(value);
                case "--runs" -> runs = Integer.parseInt(value);
                default -> {
                    System.err.println("Usage: Benchmark [--customers N] [--orders N] [--runs N]");
                    System.exit(2);
                }
            }
            i++;
        }
        Path dir = Files.createTempDirectory("minisql-bench");
        try {
            run(dir, customers, orders, runs, System.out);
        } finally {
            try (var files = Files.list(dir)) {
                for (Path p : files.toList()) {
                    Files.deleteIfExists(p);
                }
            }
            Files.deleteIfExists(dir);
        }
    }

    /** Generates the tables in {@code dir}, times every query and prints a Markdown table. */
    public static List<Result> run(Path dir, int customers, int orders, int runs, PrintStream out) throws IOException {
        generate(dir, customers, orders);
        CsvCatalog catalog = new CsvCatalog(dir);

        long loadStart = System.nanoTime();
        catalog.table("customers");
        catalog.table("orders");
        double loadMillis = (System.nanoTime() - loadStart) / 1e6;

        QueryEngine on = new QueryEngine(catalog);
        QueryEngine off = new QueryEngine(catalog, false);
        out.printf(Locale.ROOT, "%,d customers, %,d orders. Loading both CSV files: %.0f ms%n%n", customers, orders, loadMillis);
        out.println("| Query | Rows | Optimizer on | Optimizer off |");
        out.println("|---|---:|---:|---:|");
        List<Result> results = new ArrayList<>();
        for (Query q : QUERIES) {
            QueryResult answer = on.execute(q.sql());
            double onMs = median(on, q.sql(), runs);
            double offMs = -1;
            if (q.optimizerOff()) {
                if (!sameRows(answer, off.execute(q.sql()))) {
                    throw new IllegalStateException("Optimizer on and off disagree on: " + q.sql());
                }
                offMs = median(off, q.sql(), runs);
            }
            Result r = new Result(q.name(), answer.rowCount(), onMs, offMs);
            results.add(r);
            out.printf(Locale.ROOT, "| %s | %,d | %s | %s |%n", r.name(), r.rows(), ms(onMs),
                    offMs < 0 ? "not run (nested loop over every pair)" : ms(offMs));
        }
        return results;
    }

    private static String ms(double millis) {
        return millis < 10 ? String.format(Locale.ROOT, "%.2f ms", millis) : String.format(Locale.ROOT, "%.0f ms", millis);
    }

    private static boolean sameRows(QueryResult a, QueryResult b) {
        if (a.rowCount() != b.rowCount()) {
            return false;
        }
        for (int i = 0; i < a.rowCount(); i++) {
            if (!Arrays.equals(a.rows().get(i), b.rows().get(i))) {
                return false;
            }
        }
        return true;
    }

    private static double median(QueryEngine engine, String sql, int runs) {
        for (int i = 0; i < 2; i++) {
            engine.execute(sql);
        }
        double[] times = new double[Math.max(1, runs)];
        for (int i = 0; i < times.length; i++) {
            long start = System.nanoTime();
            engine.execute(sql);
            times[i] = (System.nanoTime() - start) / 1e6;
        }
        Arrays.sort(times);
        return times[times.length / 2];
    }

    /** Writes customers.csv and orders.csv with typed headers, from a fixed seed. */
    static void generate(Path dir, int customers, int orders) throws IOException {
        Random random = new Random(42);
        try (Writer w = Files.newBufferedWriter(dir.resolve("customers.csv"), StandardCharsets.UTF_8)) {
            CsvWriter csv = new CsvWriter(w);
            csv.write(List.of("id:int", "name:text", "city:text", "age:int", "premium:bool"));
            for (int id = 1; id <= customers; id++) {
                String age = random.nextInt(20) == 0 ? null : Integer.toString(18 + random.nextInt(60));
                csv.write(Arrays.asList(Integer.toString(id), "Customer " + id, CITIES[random.nextInt(CITIES.length)],
                        age, Boolean.toString(random.nextInt(4) == 0)));
            }
        }
        try (Writer w = Files.newBufferedWriter(dir.resolve("orders.csv"), StandardCharsets.UTF_8)) {
            CsvWriter csv = new CsvWriter(w);
            csv.write(List.of("id:int", "customer_id:int", "product:text", "quantity:int", "amount:double"));
            for (int id = 1; id <= orders; id++) {
                // a few orders point at customers that do not exist, like order 109 in the sample data
                int customer = 1 + random.nextInt(customers + customers / 50 + 1);
                csv.write(List.of(Integer.toString(id), Integer.toString(customer), PRODUCTS[random.nextInt(PRODUCTS.length)],
                        Integer.toString(1 + random.nextInt(4)), Double.toString(random.nextInt(100_000) / 100.0)));
            }
        }
    }
}
