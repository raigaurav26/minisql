package com.minisql.differential;

import com.minisql.catalog.CsvCatalog;
import com.minisql.differential.QueryGenerator.Sql;
import com.minisql.exec.QueryEngine;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.RepetitionInfo;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Differential testing: random tables and random queries run on minisql (with and without the
 * optimizer) and on the H2 database, and every answer must match. Rows are compared as multisets,
 * or in order when the query has ORDER BY (which always covers every output column). Numbers
 * are compared as doubles with a tiny tolerance, since H2 computes some results as decimals.
 */
class H2DifferentialTest {

    static final int QUERIES_PER_SEED = 30;

    @TempDir
    Path dir;

    @RepeatedTest(40)
    void minisqlAgreesWithH2(RepetitionInfo info) throws SQLException {
        long seed = info.getCurrentRepetition();
        Random random = new Random(seed);
        QueryGenerator gen = new QueryGenerator(random);
        CsvCatalog catalog = new CsvCatalog(dir);
        QueryEngine mini = new QueryEngine(catalog);
        QueryEngine plain = new QueryEngine(catalog, false);

        try (Connection h2 = DriverManager.getConnection("jdbc:h2:mem:diff" + seed);
             Statement st = h2.createStatement()) {
            for (QueryGenerator.Table t : QueryGenerator.TABLES) {
                Sql create = QueryGenerator.createTable(t);
                mini.execute(create.mini());
                st.execute(create.h2());
                String insert = gen.insertRows(t);
                if (insert != null) {
                    mini.execute(insert);
                    st.execute(insert);
                }
            }

            int bothRejected = 0;
            for (int q = 0; q < QUERIES_PER_SEED; q++) {
                Sql sql = gen.query();
                String where = "seed " + seed + ", query " + q + "\n  minisql: " + sql.mini() + "\n  h2:      " + sql.h2();

                List<List<Object>> expected = null;
                String h2Error = null;
                try (ResultSet rs = st.executeQuery(sql.h2())) {
                    expected = rows(rs);
                } catch (SQLException e) {
                    h2Error = e.getMessage();
                }
                List<List<Object>> actual = null;
                String miniError = null;
                try {
                    actual = normalize(mini.execute(sql.mini()).rows());
                } catch (RuntimeException e) {
                    miniError = e.getClass().getSimpleName() + ": " + e.getMessage();
                }

                if (h2Error != null && miniError != null) {
                    bothRejected++;
                    continue;
                }
                if (h2Error != null || miniError != null) {
                    fail("Only one engine failed at " + where + "\n  h2 error: " + h2Error + "\n  minisql error: " + miniError);
                }
                boolean ordered = sql.mini().contains(" ORDER BY ");
                assertSameRows(expected, actual, ordered, where);
                assertSameRows(actual, normalize(plain.execute(sql.mini()).rows()), ordered, where + "\n  (optimizer off)");
            }
            assertTrue(bothRejected <= QUERIES_PER_SEED / 10,
                    "the generator wrote " + bothRejected + " queries that both engines reject");
        }
    }

    private static List<List<Object>> rows(ResultSet rs) throws SQLException {
        int n = rs.getMetaData().getColumnCount();
        List<Object[]> rows = new ArrayList<>();
        while (rs.next()) {
            Object[] row = new Object[n];
            for (int i = 0; i < n; i++) {
                row[i] = rs.getObject(i + 1);
            }
            rows.add(row);
        }
        return normalize(rows);
    }

    /** Numbers become doubles (-0.0 becomes 0.0); text, booleans and NULL stay as they are. */
    static List<List<Object>> normalize(List<Object[]> rows) {
        List<List<Object>> result = new ArrayList<>();
        for (Object[] row : rows) {
            List<Object> values = new ArrayList<>();
            for (Object v : row) {
                if (v instanceof Number n) {
                    double d = n.doubleValue();
                    values.add(d == 0.0 ? 0.0 : d);
                } else {
                    values.add(v);
                }
            }
            result.add(values);
        }
        return result;
    }

    static void assertSameRows(List<List<Object>> expected, List<List<Object>> actual, boolean ordered, String where) {
        if (!ordered) {
            expected = sorted(expected);
            actual = sorted(actual);
        }
        String detail = where + "\n  expected: " + expected + "\n  actual:   " + actual;
        assertEquals(expected.size(), actual.size(), () -> "Row counts differ at " + detail);
        for (int r = 0; r < expected.size(); r++) {
            List<Object> e = expected.get(r);
            List<Object> a = actual.get(r);
            assertEquals(e.size(), a.size(), () -> "Column counts differ at " + detail);
            for (int c = 0; c < e.size(); c++) {
                if (!same(e.get(c), a.get(c))) {
                    fail("Row " + r + " column " + (c + 1) + " differs at " + detail);
                }
            }
        }
    }

    private static boolean same(Object x, Object y) {
        if (x instanceof Double a && y instanceof Double b) {
            return Math.abs(a - b) <= 1e-9 * Math.max(1, Math.max(Math.abs(a), Math.abs(b)));
        }
        return java.util.Objects.equals(x, y);
    }

    private static List<List<Object>> sorted(List<List<Object>> rows) {
        List<List<Object>> copy = new ArrayList<>(rows);
        copy.sort(ROW_ORDER);
        return copy;
    }

    private static final Comparator<Object> VALUE_ORDER = (x, y) -> {
        if (x == null || y == null) {
            return x == null ? (y == null ? 0 : -1) : 1;
        }
        if (!x.getClass().equals(y.getClass())) {
            return x.getClass().getName().compareTo(y.getClass().getName());
        }
        @SuppressWarnings("unchecked")
        Comparable<Object> cx = (Comparable<Object>) x;
        return cx.compareTo(y);
    };

    private static final Comparator<List<Object>> ROW_ORDER = (a, b) -> {
        for (int i = 0; i < Math.min(a.size(), b.size()); i++) {
            int c = VALUE_ORDER.compare(a.get(i), b.get(i));
            if (c != 0) {
                return c;
            }
        }
        return Integer.compare(a.size(), b.size());
    };

    @SuppressWarnings("unused")
    private static String show(Object[] row) {
        return Arrays.toString(row);
    }
}
