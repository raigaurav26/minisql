package com.minisql.exec;

import com.minisql.catalog.CsvCatalog;
import com.minisql.error.QueryException;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** ORDER BY, LIMIT/OFFSET, DISTINCT, LIKE, IN, BETWEEN and CASE over the sample data. */
class SortLimitDistinctTest {

    private final QueryEngine engine = new QueryEngine(new CsvCatalog(Path.of("data")));

    private List<Object> column(String sql) {
        List<Object> values = new ArrayList<>();
        for (Object[] row : engine.execute(sql).rows()) {
            values.add(row[0]);
        }
        return values;
    }

    private QueryException fails(String sql) {
        return assertThrows(QueryException.class, () -> engine.execute(sql));
    }

    @Test
    void orderByAscendingPutsNullsLast() {
        assertEquals(List.of("Meera Iyer", "Aarav Shah", "Neha Kulkarni", "Diya Patel", "Sharma, Ananya",
                        "Kabir Rao", "Ishaan Gupta", "Rohan Das"),
                column("SELECT name FROM customers ORDER BY age"));
    }

    @Test
    void orderByDescendingAlsoPutsNullsLast() {
        assertEquals(List.of("Ishaan Gupta", "Kabir Rao", "Sharma, Ananya", "Diya Patel", "Neha Kulkarni",
                        "Aarav Shah", "Meera Iyer", "Rohan Das"),
                column("SELECT name FROM customers ORDER BY age DESC"));
    }

    @Test
    void multipleKeys() {
        assertEquals(List.of("Ishaan Gupta", "Diya Patel", "Neha Kulkarni", "Aarav Shah", "Sharma, Ananya",
                        "Rohan Das", "Meera Iyer", "Kabir Rao"),
                column("SELECT name FROM customers ORDER BY city DESC, name ASC"));
    }

    @Test
    void sortIsStable() {
        assertEquals(List.of("Diya Patel", "Meera Iyer", "Rohan Das", "Ishaan Gupta",
                        "Aarav Shah", "Kabir Rao", "Sharma, Ananya", "Neha Kulkarni"),
                column("SELECT name FROM customers ORDER BY premium"),
                "false before true, ties in file order, NULL last");
    }

    @Test
    void orderByColumnNotInSelectList() {
        QueryResult r = engine.execute("SELECT name FROM customers ORDER BY pincode LIMIT 3");
        assertEquals(List.of("name"), r.columns(), "the hidden sort column is removed");
        assertEquals(1, r.rows().get(0).length);
        assertEquals(List.of("Aarav Shah", "Sharma, Ananya", "Ishaan Gupta"),
                column("SELECT name FROM customers ORDER BY pincode LIMIT 3"));
    }

    @Test
    void orderByPositionAliasAndExpression() {
        assertEquals(column("SELECT name FROM customers ORDER BY age DESC"),
                column("SELECT name, age FROM customers ORDER BY 2 DESC"));
        assertEquals(List.of("27\" monitor"),
                column("SELECT product, amount / quantity AS unit FROM orders ORDER BY unit DESC LIMIT 1"));
        assertEquals(List.of("AARAV SHAH"), column("SELECT UPPER(name) FROM customers ORDER BY UPPER(name) LIMIT 1"));
        assertEquals(List.of("Rohan Das"), column("SELECT name FROM customers ORDER BY age IS NULL DESC, name LIMIT 1"));
    }

    @Test
    void aliasWinsOverInputColumn() {
        // "age" here is the alias for -age, so sorting by it reverses the real ages.
        assertEquals(List.of("Ishaan Gupta", "Kabir Rao"),
                column("SELECT name, -age AS age FROM customers ORDER BY age LIMIT 2"));
    }

    @Test
    void badOrderByPosition() {
        assertEquals("ORDER BY position 3 is not in the select list (1 to 2)",
                fails("SELECT name, age FROM customers ORDER BY 3").getMessage());
        assertEquals("ORDER BY position 0 is not in the select list (1 to 1)",
                fails("SELECT name FROM customers ORDER BY 0").getMessage());
    }

    @Test
    void limitAndOffset() {
        assertEquals(List.of("Ishaan Gupta", "Kabir Rao", "Sharma, Ananya"),
                column("SELECT name FROM customers ORDER BY age DESC LIMIT 3"));
        assertEquals(List.of("Sharma, Ananya", "Diya Patel"),
                column("SELECT name FROM customers ORDER BY age DESC LIMIT 2 OFFSET 2"));
        assertEquals(List.of("Aarav Shah", "Meera Iyer", "Rohan Das"),
                column("SELECT name FROM customers ORDER BY age DESC OFFSET 5"));
        assertEquals(List.of(), column("SELECT name FROM customers LIMIT 0"));
        assertEquals(List.of(), column("SELECT name FROM customers OFFSET 100"));
        assertEquals(4, column("SELECT name FROM customers LIMIT 2 * 2").size());
    }

    @Test
    void limitMustBeAConstantNonNegativeInteger() {
        assertEquals("LIMIT must not be negative", fails("SELECT name FROM customers LIMIT -1").getMessage());
        assertEquals("LIMIT must be an integer but got DOUBLE", fails("SELECT name FROM customers LIMIT 1.5").getMessage());
        assertEquals("OFFSET must be an integer but got NULL", fails("SELECT name FROM customers OFFSET NULL").getMessage());
        assertEquals("LIMIT must be a constant: Unknown column 'age'", fails("SELECT name FROM customers LIMIT age").getMessage());
    }

    @Test
    void limitStopsPullingRowsEarly() {
        int[] pulled = {0};
        Operator counting = new Operator() {
            @Override
            public List<BoundColumn> columns() {
                return List.of();
            }

            @Override
            public void open() {
            }

            @Override
            public Object[] next() {
                pulled[0]++;
                return new Object[0];
            }

            @Override
            public void close() {
            }
        };
        Limit limit = new Limit(counting, 3, 2);
        limit.open();
        int returned = 0;
        while (limit.next() != null) {
            returned++;
        }
        assertEquals(3, returned);
        assertEquals(5, pulled[0], "2 skipped + 3 returned, nothing more from an endless input");
    }

    @Test
    void distinctKeepsFirstOccurrence() {
        assertEquals(List.of("Mumbai", "Pune", "Bengaluru", "Chennai", "Kolkata", "Thane"),
                column("SELECT DISTINCT city FROM customers"));
        assertEquals(List.of("Bengaluru", "Chennai", "Kolkata", "Mumbai", "Pune", "Thane"),
                column("SELECT DISTINCT city FROM customers ORDER BY city"));
    }

    @Test
    void distinctTreatsNullsAsEqual() {
        assertEquals(Arrays.asList(true, false, null), column("SELECT DISTINCT premium FROM customers"));
    }

    @Test
    void distinctOverSeveralColumns() {
        assertEquals(7, engine.execute("SELECT DISTINCT city, premium FROM customers").rowCount());
    }

    @Test
    void distinctWithLimit() {
        assertEquals(List.of("Mumbai", "Pune"), column("SELECT DISTINCT city FROM customers LIMIT 2"));
    }

    @Test
    void distinctOrderByMustBeSelected() {
        assertEquals("With SELECT DISTINCT, ORDER BY expressions must appear in the select list: age",
                fails("SELECT DISTINCT city FROM customers ORDER BY age").getMessage());
    }

    @Test
    void likeInAndBetweenOnRealData() {
        assertEquals(List.of("Sharma, Ananya", "Ishaan Gupta"), column("SELECT name FROM customers WHERE name LIKE '%a'"));
        assertEquals(List.of("Meera Iyer", "Neha Kulkarni"), column("SELECT name FROM customers WHERE name LIKE '_e%'"));
        assertEquals(List.of("Diya Patel", "Ishaan Gupta", "Neha Kulkarni"),
                column("SELECT name FROM customers WHERE city IN ('Pune', 'Thane')"));
        assertEquals(List.of("Diya Patel", "Sharma, Ananya", "Neha Kulkarni"),
                column("SELECT name FROM customers WHERE age BETWEEN 30 AND 40"));
        assertEquals(List.of("Aarav Shah", "Kabir Rao", "Meera Iyer", "Ishaan Gupta"),
                column("SELECT name FROM customers WHERE age NOT BETWEEN 30 AND 40"),
                "Rohan has no age, so he is in neither list");
        assertEquals(List.of(), column("SELECT name FROM customers WHERE age NOT IN (29, NULL)"));
    }

    @Test
    void caseOnRealData() {
        QueryResult r = engine.execute("""
                SELECT name,
                       CASE WHEN age < 30 THEN 'young' WHEN age < 40 THEN 'mid' ELSE 'senior' END AS band
                FROM customers
                WHERE id IN (1, 2, 5, 7)
                ORDER BY id""");
        assertEquals(List.of("name", "band"), r.columns());
        assertEquals(List.of("young", "mid", "senior", "senior"),
                r.rows().stream().map(row -> row[1]).toList(), "NULL age falls through to ELSE");
    }

    @Test
    void everythingTogether() {
        String table = engine.execute("""
                SELECT DISTINCT city, premium
                FROM customers
                WHERE city LIKE '%e%' AND premium IS NOT NULL
                ORDER BY city DESC, premium
                LIMIT 3""").format();
        assertEquals("""
                +---------+---------+
                | city    | premium |
                +---------+---------+
                | Thane   | false   |
                | Pune    | false   |
                | Chennai | false   |
                +---------+---------+
                3 rows
                """, table);
    }
}
