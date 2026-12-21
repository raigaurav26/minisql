package com.minisql.parser;

import com.minisql.ast.Expr;
import com.minisql.ast.FromItem;
import com.minisql.ast.FromItem.JoinType;
import com.minisql.ast.Select;
import com.minisql.ast.SelectItem;
import com.minisql.error.SqlSyntaxException;
import org.junit.jupiter.api.Test;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

class SelectParserTest {

    private static SqlSyntaxException fails(String sql) {
        return assertThrows(SqlSyntaxException.class, () -> Parser.parse(sql));
    }

    @Test
    void simplestSelect() {
        Select s = Parser.parseSelect("SELECT name FROM users");
        assertFalse(s.distinct());
        assertEquals(1, s.items().size());
        assertEquals(new SelectItem(new Expr.ColumnRef("name"), null), s.items().get(0));
        assertEquals(new FromItem.TableRef("users", null), s.from());
        assertNull(s.where());
        assertTrue(s.groupBy().isEmpty());
        assertTrue(s.orderBy().isEmpty());
        assertNull(s.limit());
    }

    @Test
    void selectWithoutFrom() {
        Select s = Parser.parseSelect("SELECT 1 + 2 AS three;");
        assertNull(s.from());
        assertEquals("three", s.items().get(0).alias());
    }

    @Test
    void starAndQualifiedStar() {
        Select s = Parser.parseSelect("SELECT *, u.* FROM users u");
        assertEquals(new Expr.Star(null), s.items().get(0).expr());
        assertEquals(new Expr.Star("u"), s.items().get(1).expr());
    }

    @Test
    void starNeedsFrom() {
        assertTrue(fails("SELECT *").reason().startsWith("SELECT * needs a FROM clause"));
    }

    @Test
    void aliasesWithAndWithoutAs() {
        Select s = Parser.parseSelect("SELECT price * qty AS total, name n, city \"City\" FROM orders AS o");
        assertEquals("total", s.items().get(0).alias());
        assertEquals("n", s.items().get(1).alias());
        assertEquals("City", s.items().get(2).alias());
        assertEquals(new FromItem.TableRef("orders", "o"), s.from());
        assertEquals("o", ((FromItem.TableRef) s.from()).visibleName());
    }

    @Test
    void keywordCannotBeBareAlias() {
        SqlSyntaxException e = fails("SELECT a AS FROM t");
        assertEquals("Expected alias after AS but found 'FROM'", e.reason());
    }

    @Test
    void fullClauseOrder() {
        Select s = Parser.parseSelect("""
                SELECT DISTINCT city, COUNT(*) AS n
                FROM customers
                WHERE age >= 18 AND city IS NOT NULL
                GROUP BY city
                HAVING COUNT(*) > 1
                ORDER BY n DESC, city
                LIMIT 10 OFFSET 20
                """);
        assertTrue(s.distinct());
        assertNotNull(s.where());
        assertEquals(1, s.groupBy().size());
        assertNotNull(s.having());
        assertEquals(2, s.orderBy().size());
        assertTrue(s.orderBy().get(0).descending());
        assertFalse(s.orderBy().get(1).descending());
        assertEquals(new Expr.Literal(10L), s.limit());
        assertEquals(new Expr.Literal(20L), s.offset());
    }

    @Test
    void orderByAscIsDefault() {
        Select s = Parser.parseSelect("SELECT a FROM t ORDER BY a ASC, b");
        assertFalse(s.orderBy().get(0).descending());
        assertFalse(s.orderBy().get(1).descending());
    }

    @Test
    void offsetWithoutLimit() {
        Select s = Parser.parseSelect("SELECT a FROM t OFFSET 5");
        assertNull(s.limit());
        assertEquals(new Expr.Literal(5L), s.offset());
    }

    @Test
    void innerJoin() {
        Select s = Parser.parseSelect("SELECT * FROM orders o JOIN customers c ON o.customer_id = c.id");
        FromItem.Join j = (FromItem.Join) s.from();
        assertEquals(JoinType.INNER, j.type());
        assertEquals(new FromItem.TableRef("orders", "o"), j.left());
        assertEquals(new FromItem.TableRef("customers", "c"), j.right());
        assertEquals("(o.customer_id = c.id)", j.condition().toSql());
        assertEquals(JoinType.INNER,
                ((FromItem.Join) Parser.parseSelect("SELECT * FROM a INNER JOIN b ON a.x = b.x").from()).type());
    }

    @Test
    void leftJoinWithAndWithoutOuter() {
        assertEquals(JoinType.LEFT,
                ((FromItem.Join) Parser.parseSelect("SELECT * FROM a LEFT JOIN b ON a.x = b.x").from()).type());
        assertEquals(JoinType.LEFT,
                ((FromItem.Join) Parser.parseSelect("SELECT * FROM a LEFT OUTER JOIN b ON a.x = b.x").from()).type());
    }

    @Test
    void crossJoinAndComma() {
        FromItem.Join j = (FromItem.Join) Parser.parseSelect("SELECT * FROM a CROSS JOIN b").from();
        assertEquals(JoinType.CROSS, j.type());
        assertNull(j.condition());
        FromItem.Join comma = (FromItem.Join) Parser.parseSelect("SELECT * FROM a, b").from();
        assertEquals(JoinType.CROSS, comma.type());
    }

    @Test
    void joinsAreLeftDeep() {
        FromItem.Join top = (FromItem.Join) Parser.parseSelect(
                "SELECT * FROM a JOIN b ON a.id = b.a_id LEFT JOIN c ON b.id = c.b_id").from();
        assertEquals(JoinType.LEFT, top.type());
        assertEquals(new FromItem.TableRef("c", null), top.right());
        FromItem.Join inner = (FromItem.Join) top.left();
        assertEquals(JoinType.INNER, inner.type());
        assertEquals(new FromItem.TableRef("a", null), inner.left());
    }

    @Test
    void joinNeedsOn() {
        SqlSyntaxException e = fails("SELECT * FROM a JOIN b WHERE x = 1");
        assertEquals("Expected ON and a join condition but found 'WHERE'", e.reason());
    }

    @Test
    void errorPositionsPointAtTheProblem() {
        SqlSyntaxException e = fails("SELECT name\nFROM users\nWHERE age >");
        assertEquals("Expected an expression but found end of input", e.reason());
        assertEquals(3, e.line());
        assertEquals(12, e.column());
    }

    @Test
    void trailingGarbage() {
        SqlSyntaxException e = fails("SELECT a FROM t extra junk");
        assertEquals("Expected end of statement but found 'junk'", e.reason());
    }

    @Test
    void onlyOneStatement() {
        SqlSyntaxException e = fails("SELECT 1; SELECT 2");
        assertEquals("Expected end of statement but found 'SELECT'", e.reason());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   ", "FROM t", "DELETE FROM t", "42"})
    void notAStatement(String sql) {
        assertTrue(fails(sql).reason().startsWith("Expected a statement"));
    }

    @Test
    void missingPieces() {
        assertEquals("Expected an expression but found 'FROM'", fails("SELECT FROM t").reason());
        assertEquals("Expected table name but found end of input", fails("SELECT a FROM").reason());
        assertEquals("Expected BY after GROUP but found 'city'", fails("SELECT a FROM t GROUP city").reason());
        assertEquals("Expected BY after ORDER but found 'a'", fails("SELECT a FROM t ORDER a").reason());
        assertEquals("Expected an expression but found ','", fails("SELECT a, , b FROM t").reason());
    }

    @Test
    void lexerErrorsSurfaceThroughParser() {
        assertEquals("Unterminated string literal", fails("SELECT 'abc").reason());
    }

    @Test
    void createTableAndInsertParse() {
        var create = (com.minisql.ast.CreateTable) Parser.parse("create table if not exists T (Id INTEGER, name VARCHAR(30))");
        assertEquals("t", create.name());
        assertTrue(create.ifNotExists());
        assertEquals(List.of(new com.minisql.ast.ColumnDef("id", com.minisql.types.DataType.INT),
                new com.minisql.ast.ColumnDef("name", com.minisql.types.DataType.TEXT)), create.columns());

        var insert = (com.minisql.ast.Insert) Parser.parse("INSERT INTO t (a, b) VALUES (1, 'x'), (2, NULL);");
        assertEquals(List.of("a", "b"), insert.columns());
        assertEquals(2, insert.values().size());
        assertNull(insert.query());
        assertNotNull(((com.minisql.ast.Insert) Parser.parse("INSERT INTO t SELECT * FROM u")).query());
    }

    @Test
    void badCreateTableAndInsert() {
        assertEquals("Expected TABLE after CREATE but found 'INDEX'",
                assertThrows(SqlSyntaxException.class, () -> Parser.parse("CREATE INDEX i")).reason());
        assertEquals("Expected a column type (int, double, text or bool) but found ')'",
                assertThrows(SqlSyntaxException.class, () -> Parser.parse("CREATE TABLE t (a)")).reason());
        assertEquals("Expected INTO after INSERT but found 't'",
                assertThrows(SqlSyntaxException.class, () -> Parser.parse("INSERT t VALUES (1)")).reason());
        assertEquals("Expected VALUES or SELECT but found end of input",
                assertThrows(SqlSyntaxException.class, () -> Parser.parse("INSERT INTO t")).reason());
        assertEquals("Column 'a' is listed more than once",
                assertThrows(SqlSyntaxException.class, () -> Parser.parse("INSERT INTO t (a, a) VALUES (1, 2)")).reason());
    }
}
