package com.minisql.exec;

import com.minisql.catalog.CsvCatalog;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.RepetitionInfo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

/** ORDER BY ... LIMIT keeps only the top rows in a heap; it must give exactly what a full sort gives. */
class TopNSortTest {

    @TempDir
    Path dir;

    @Test
    void planShowsTop() {
        QueryEngine engine = new QueryEngine(new CsvCatalog(Path.of("data")));
        List<Object> plan = engine.execute("EXPLAIN SELECT id FROM orders ORDER BY amount DESC LIMIT 2 OFFSET 3")
                .rows().stream().map(r -> r[0]).toList();
        assertTrue(plan.toString().contains("Sort(amount DESC; top 5)"), plan.toString());
        List<Object> noLimit = engine.execute("EXPLAIN SELECT id FROM orders ORDER BY amount")
                .rows().stream().map(r -> r[0]).toList();
        assertTrue(noLimit.toString().contains("Sort(amount)"), noLimit.toString());
        assertEquals(List.of(), engine.execute("SELECT id FROM orders ORDER BY amount LIMIT 0").rows());
    }

    @RepeatedTest(50)
    void topRowsMatchAFullSort(RepetitionInfo info) throws IOException {
        Random random = new Random(info.getCurrentRepetition());
        StringBuilder csv = new StringBuilder("id:int,k:int,s:text\n");
        int n = random.nextInt(60);
        for (int i = 0; i < n; i++) {
            // few distinct keys and NULLs, so ties are common and stability matters
            csv.append(i).append(',')
                    .append(random.nextInt(5) == 0 ? "" : Integer.toString(random.nextInt(6))).append(',')
                    .append(random.nextInt(5) == 0 ? "" : "s" + random.nextInt(4)).append('\n');
        }
        Files.writeString(dir.resolve("t.csv"), csv);
        QueryEngine engine = new QueryEngine(new CsvCatalog(dir));
        String order = "ORDER BY " + (random.nextBoolean() ? "k DESC" : "k") + (random.nextBoolean() ? ", s" : "");
        int limit = random.nextInt(70);
        int offset = random.nextInt(5);
        List<List<Object>> all = engine.execute("SELECT id, k, s FROM t " + order).rows().stream().map(Arrays::asList).toList();
        List<List<Object>> expected = all.subList(Math.min(offset, all.size()), Math.min(offset + limit, all.size()));
        List<List<Object>> actual = engine.execute("SELECT id, k, s FROM t " + order + " LIMIT " + limit + " OFFSET " + offset)
                .rows().stream().map(Arrays::asList).toList();
        assertEquals(expected, actual, order + " LIMIT " + limit + " OFFSET " + offset);
    }
}
