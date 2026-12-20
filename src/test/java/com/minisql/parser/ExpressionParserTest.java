package com.minisql.parser;

import com.minisql.ast.BinaryOp;
import com.minisql.ast.Expr;
import com.minisql.ast.UnaryOp;
import com.minisql.error.SqlSyntaxException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ExpressionParserTest {

    /** Parses and prints back with full parentheses, which makes precedence visible. */
    private static String shape(String sql) {
        return Parser.parseExpression(sql).toSql();
    }

    private static SqlSyntaxException fails(String sql) {
        return assertThrows(SqlSyntaxException.class, () -> Parser.parseExpression(sql));
    }

    @Test
    void literals() {
        assertEquals(new Expr.Literal(42L), Parser.parseExpression("42"));
        assertEquals(new Expr.Literal(new BigDecimal("2.5")), Parser.parseExpression("2.5"));
        assertEquals(new Expr.Literal("Pune"), Parser.parseExpression("'Pune'"));
        assertEquals(new Expr.Literal(true), Parser.parseExpression("TRUE"));
        assertEquals(new Expr.Literal(false), Parser.parseExpression("false"));
        assertEquals(Expr.Literal.NULL, Parser.parseExpression("NULL"));
    }

    @Test
    void columns() {
        assertEquals(new Expr.ColumnRef("age"), Parser.parseExpression("Age"));
        assertEquals(new Expr.ColumnRef("u", "age"), Parser.parseExpression("u.age"));
        assertEquals(new Expr.ColumnRef("Order Items", "Qty"), Parser.parseExpression("\"Order Items\".\"Qty\""));
    }

    @ParameterizedTest(name = "{0}  =>  {1}")
    @CsvSource(delimiter = '|', value = {
            "1 + 2 * 3                | (1 + (2 * 3))",
            "(1 + 2) * 3              | ((1 + 2) * 3)",
            "1 - 2 - 3                | ((1 - 2) - 3)",
            "8 / 4 / 2                | ((8 / 4) / 2)",
            "10 % 3 * 2               | ((10 % 3) * 2)",
            "-a * b                   | ((-a) * b)",
            "- - 1                    | (-(-1))",
            "+a                       | (+a)",
            "a + b > c * d            | ((a + b) > (c * d))",
            "a = 1 OR b = 2 AND c = 3 | ((a = 1) OR ((b = 2) AND (c = 3)))",
            "a OR b OR c              | ((a OR b) OR c)",
            "NOT a = 1                | (NOT (a = 1))",
            "NOT NOT a                | (NOT (NOT a))",
            "NOT a AND b              | ((NOT a) AND b)",
            "a <> 1                   | (a <> 1)",
            "a != 1                   | (a <> 1)",
            "a <= 1 AND a >= 0        | ((a <= 1) AND (a >= 0))",
    })
    void precedenceAndAssociativity(String input, String expected) {
        assertEquals(expected, shape(input));
    }

    @Test
    void concatenation() {
        assertEquals("((a || b) || c)", shape("a || b || c"));
        assertEquals("((a || b) = c)", shape("a || b = c"));
        assertEquals("((a + 1) || b)", shape("a + 1 || b"));
    }

    @Test
    void unaryAndBinaryMinusTree() {
        Expr e = Parser.parseExpression("a - -1");
        assertEquals(new Expr.Binary(BinaryOp.SUBTRACT, new Expr.ColumnRef("a"),
                new Expr.Unary(UnaryOp.NEGATE, new Expr.Literal(1L))), e);
    }

    @Test
    void isNull() {
        assertEquals(new Expr.IsNull(new Expr.ColumnRef("email"), false), Parser.parseExpression("email IS NULL"));
        assertEquals(new Expr.IsNull(new Expr.ColumnRef("email"), true), Parser.parseExpression("email IS NOT NULL"));
        assertEquals("((a IS NULL) OR (b IS NOT NULL))", shape("a IS NULL OR b IS NOT NULL"));
    }

    @Test
    void inList() {
        assertEquals("(city IN ('Pune', 'Mumbai'))", shape("city IN ('Pune', 'Mumbai')"));
        assertEquals("(id NOT IN (1, 2, 3))", shape("id NOT IN (1, 2, 3)"));
        assertEquals("((NOT (id IN (1))) AND x)", shape("NOT id IN (1) AND x"));
    }

    @Test
    void between() {
        assertEquals("(age BETWEEN 18 AND 30)", shape("age BETWEEN 18 AND 30"));
        assertEquals("((age NOT BETWEEN (1 + 1) AND 30) AND active)", shape("age NOT BETWEEN 1 + 1 AND 30 AND active"));
    }

    @Test
    void like() {
        assertEquals("(name LIKE 'G%')", shape("name LIKE 'G%'"));
        assertEquals("(name NOT LIKE ('%' || x))", shape("name NOT LIKE '%' || x"));
    }

    @Test
    void functionCalls() {
        assertEquals(new Expr.FunctionCall("upper", List.of(new Expr.ColumnRef("name")), false),
                Parser.parseExpression("UPPER(name)"));
        assertEquals("COALESCE(a, b, 0)", shape("coalesce(a, b, 0)"));
        assertEquals("NOW()", shape("now()"));
        assertEquals("COUNT(DISTINCT city)", shape("count(distinct city)"));
        assertEquals("(SUM((price * qty)) / COUNT(*))", shape("SUM(price * qty) / COUNT(*)"));
    }

    @Test
    void countStarIsRecognised() {
        Expr.FunctionCall call = (Expr.FunctionCall) Parser.parseExpression("COUNT(*)");
        assertTrue(call.isCountStar());
        assertFalse(((Expr.FunctionCall) Parser.parseExpression("COUNT(x)")).isCountStar());
    }

    @Test
    void starOnlyInCount() {
        SqlSyntaxException e = fails("SUM(*)");
        assertTrue(e.reason().startsWith("* is only allowed in COUNT(*)"), e.reason());
        assertEquals(5, e.column());
    }

    @Test
    void searchedCase() {
        assertEquals("(CASE WHEN (age < 18) THEN 'minor' WHEN (age < 60) THEN 'adult' ELSE 'senior' END)",
                shape("CASE WHEN age < 18 THEN 'minor' WHEN age < 60 THEN 'adult' ELSE 'senior' END"));
    }

    @Test
    void simpleCaseWithoutElse() {
        Expr.Case c = (Expr.Case) Parser.parseExpression("CASE status WHEN 'A' THEN 1 WHEN 'B' THEN 2 END");
        assertEquals(new Expr.ColumnRef("status"), c.operand());
        assertEquals(2, c.whens().size());
        assertNull(c.elseResult());
    }

    @Test
    void caseNeedsWhenAndEnd() {
        assertTrue(fails("CASE ELSE 1 END").reason().startsWith("Expected WHEN in CASE"));
        assertTrue(fails("CASE WHEN a THEN 1").reason().startsWith("Expected END to close CASE"));
    }

    @Test
    void chainedComparisonIsRejected() {
        SqlSyntaxException e = fails("a = b = c");
        assertTrue(e.reason().startsWith("Comparisons cannot be chained"), e.reason());
        assertEquals(7, e.column());
        assertEquals("((a = b) = c)", shape("(a = b) = c"));
    }

    @Test
    void errorsNameWhatWasFound() {
        SqlSyntaxException e = fails("1 +");
        assertEquals("Expected an expression but found end of input", e.reason());
        e = fails("(1 + 2");
        assertEquals("Expected ) but found end of input", e.reason());
        e = fails("a IS 5");
        assertEquals("Expected NULL after IS but found '5'", e.reason());
        e = fails("1 2");
        assertEquals("Expected end of expression but found '2'", e.reason());
        e = fails("u.");
        assertEquals("Expected column name after '.' but found end of input", e.reason());
    }

    @Test
    void subqueriesParse() {
        assertInstanceOf(Expr.InSubquery.class, Parser.parseExpression("a IN (SELECT 1)"));
        Expr.InSubquery notIn = (Expr.InSubquery) Parser.parseExpression("a NOT IN (SELECT id FROM t)");
        assertTrue(notIn.negated());
        assertInstanceOf(Expr.ScalarSubquery.class, Parser.parseExpression("(SELECT 1)"));
        assertInstanceOf(Expr.Exists.class, Parser.parseExpression("EXISTS (SELECT 1 FROM t)"));
        assertEquals("(NOT (EXISTS (SELECT 1 FROM t)))", shape("NOT EXISTS (SELECT 1 FROM t)"));
        assertEquals("(x > (SELECT MAX(y) FROM t))", shape("x > (SELECT MAX(y) FROM t)"));
    }

    @Test
    void badSubqueries() {
        assertTrue(fails("EXISTS 1").reason().contains("("), fails("EXISTS 1").reason());
        assertTrue(fails("EXISTS (1)").reason().startsWith("Expected SELECT after EXISTS ("));
        assertTrue(fails("a IN (SELECT 1").reason().contains(") to close the subquery"));
    }

    @Test
    void bareStarIsRejectedInExpressions() {
        assertTrue(fails("a + *").reason().startsWith("* is only allowed"));
    }

    @Test
    void deepNestingIsRejectedNotStackOverflow() {
        String deep = "(".repeat(5000) + "1" + ")".repeat(5000);
        assertTrue(fails(deep).reason().startsWith("Expression is nested too deeply"));
        assertTrue(fails("- ".repeat(5000) + "1").reason().startsWith("Expression is nested too deeply"));
        assertTrue(fails("NOT ".repeat(5000) + "1").reason().startsWith("Expression is nested too deeply"));
        String ok = "(".repeat(50) + "1" + ")".repeat(50);
        assertEquals(new Expr.Literal(1L), Parser.parseExpression(ok));
    }

    @Test
    void longFlatExpressionsAreFine() {
        String sum = String.join(" + ", java.util.Collections.nCopies(5000, "1"));
        assertInstanceOf(Expr.Binary.class, Parser.parseExpression(sum));
    }

    @Test
    void stringLiteralPrintsWithEscapes() {
        assertEquals("'it''s'", shape("'it''s'"));
    }

    @Test
    void keywordNamedColumnPrintsQuoted() {
        assertEquals("\"order\"", shape("\"order\""));
        assertEquals("\"Mixed\"", shape("\"Mixed\""));
        assertEquals("plain_1", shape("Plain_1"));
    }
}
