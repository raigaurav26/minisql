package com.minisql.bench;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Runs the benchmark at a tiny size: every query works, and optimizer on and off agree. */
class BenchmarkTest {

    @Test
    void smallRun(@TempDir Path dir) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        List<Benchmark.Result> results = Benchmark.run(dir, 200, 3000, 1, new PrintStream(bytes, true, StandardCharsets.UTF_8));
        assertEquals(Benchmark.QUERIES.size(), results.size());
        String out = bytes.toString(StandardCharsets.UTF_8);
        assertTrue(out.startsWith("200 customers, 3,000 orders."), out);
        assertTrue(out.contains("| Sort, top 100 | 100 |"), out);
        assertEquals(10, results.get(1).rows());
        assertEquals(12, results.get(6).rows()); // every product appears in 3,000 orders
        for (Benchmark.Result r : results) {
            assertTrue(r.onMillis() >= 0);
        }
    }
}
