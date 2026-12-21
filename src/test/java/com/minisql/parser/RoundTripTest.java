package com.minisql.parser;

import com.minisql.ast.BinaryOp;
import com.minisql.ast.Expr;
import com.minisql.ast.Statement;
import com.minisql.ast.UnaryOp;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

/** Printing a parsed tree back to SQL and parsing it again must give the same tree. */
class RoundTripTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT name FROM users",
            "CREATE TABLE notes (id int, \"Body\" text, score double, done bool)",
            "CREATE TABLE IF NOT EXISTS t (a varchar(20))",
            "INSERT INTO t VALUES (1, 'a'), (2 + 3, NULL)",
            "INSERT INTO t (b, a) SELECT name, id FROM u WHERE id IN (SELECT x FROM v)",
            "INSERT INTO t WITH w AS (SELECT 1 AS x) SELECT x FROM w",
            "SELECT name FROM t WHERE id IN (SELECT id FROM u) AND id NOT IN (SELECT a FROM b WHERE a > 1)",
            "WITH a AS (SELECT 1 AS x), b AS (SELECT x FROM a) SELECT x FROM b",
            "SELECT (SELECT MAX(age) FROM c), EXISTS (SELECT 1 FROM d) FROM t WHERE NOT EXISTS (SELECT 1 FROM e)",
            "SELECT DISTINCT city FROM customers WHERE age BETWEEN 18 AND 30 ORDER BY city DESC LIMIT 5",
            "SELECT c.city, COUNT(*) AS n, AVG(o.amount) FROM orders o JOIN customers c ON o.customer_id = c.id "
                    + "WHERE o.amount > 100.50 AND c.city IN ('Pune', 'Mumbai') GROUP BY c.city HAVING COUNT(*) >= 2 "
                    + "ORDER BY n DESC LIMIT 10 OFFSET 2",
            "SELECT * FROM a LEFT JOIN b ON a.id = b.a_id CROSS JOIN c",
            "SELECT \"Order\".\"Qty\" AS \"select\" FROM \"Order\"",
            "SELECT CASE WHEN x IS NULL THEN 'none' ELSE x || '!' END FROM t",
            "SELECT -a, NOT b, 'it''s', TRUE, NULL, 1.5e3 FROM t",
            "SELECT COUNT(DISTINCT city) FROM t WHERE name NOT LIKE 'A%' AND id NOT IN (1, 2)",
            "EXPLAIN SELECT a FROM t WHERE b > 1",
            "EXPLAIN ANALYZE SELECT COUNT(*) FROM t GROUP BY c",
    })
    void statementsRoundTrip(String sql) {
        Statement first = Parser.parse(sql);
        String printed = first.toSql();
        Statement second = Parser.parse(printed);
        assertEquals(printed, second.toSql(), "printing is stable");
        assertEquals(first, Parser.parse(printed), () -> "tree changed after printing: " + printed);
    }

    @Test
    void decimalExponentKeepsItsValue() {
        Expr.Literal original = (Expr.Literal) Parser.parseExpression("1.5e3");
        Expr.Literal reparsed = (Expr.Literal) Parser.parseExpression(original.toSql());
        assertEquals(0, ((java.math.BigDecimal) original.value()).compareTo((java.math.BigDecimal) reparsed.value()));
    }

    /** Random expression trees, printed and re-parsed. Catches any precedence or printing mismatch. */
    @RepeatedTest(300)
    void randomExpressionsRoundTrip(org.junit.jupiter.api.RepetitionInfo info) {
        Random random = new Random(info.getCurrentRepetition());
        Expr tree = randomExpr(random, 5);
        String printed = tree.toSql();
        Expr reparsed = Parser.parseExpression(printed);
        assertEquals(printed, reparsed.toSql(), "seed " + info.getCurrentRepetition());
    }

    private static Expr randomExpr(Random r, int depth) {
        if (depth == 0 || r.nextInt(4) == 0) {
            return switch (r.nextInt(6)) {
                case 0 -> new Expr.Literal((long) r.nextInt(100));
                case 1 -> new Expr.Literal("s" + r.nextInt(10));
                case 2 -> new Expr.Literal(r.nextBoolean());
                case 3 -> Expr.Literal.NULL;
                case 4 -> new Expr.ColumnRef("t" + r.nextInt(3), "c" + r.nextInt(3));
                default -> new Expr.ColumnRef("col" + r.nextInt(5));
            };
        }
        int d = depth - 1;
        return switch (r.nextInt(9)) {
            case 0, 1, 2 -> new Expr.Binary(BinaryOp.values()[r.nextInt(BinaryOp.values().length)],
                    randomExpr(r, d), randomExpr(r, d));
            case 3 -> new Expr.Unary(UnaryOp.values()[r.nextInt(UnaryOp.values().length)], randomExpr(r, d));
            case 4 -> new Expr.IsNull(randomExpr(r, d), r.nextBoolean());
            case 5 -> {
                List<Expr> values = new ArrayList<>();
                for (int i = 0, n = 1 + r.nextInt(3); i < n; i++) {
                    values.add(randomExpr(r, d));
                }
                yield new Expr.InList(randomExpr(r, d), values, r.nextBoolean());
            }
            case 6 -> new Expr.Between(randomExpr(r, d), randomExpr(r, d), randomExpr(r, d), r.nextBoolean());
            case 7 -> new Expr.Like(randomExpr(r, d), randomExpr(r, d), r.nextBoolean());
            default -> new Expr.FunctionCall("f" + r.nextInt(3), List.of(randomExpr(r, d), randomExpr(r, d)),
                    r.nextInt(5) == 0);
        };
    }
}
