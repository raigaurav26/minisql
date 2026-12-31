package com.minisql.exec;

import com.minisql.catalog.Catalog;
import com.minisql.catalog.Table;
import com.minisql.error.CatalogException;
import com.minisql.error.QueryException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Expressions evaluated with {@code SELECT expr} and no table. */
class ExpressionEvalTest {

    private static final QueryEngine ENGINE = new QueryEngine(new Catalog() {
        @Override
        public Table table(String name) {
            throw new CatalogException("no tables");
        }

        @Override
        public List<String> tableNames() {
            return List.of();
        }
    });

    private static Object eval(String expr) {
        QueryResult r = ENGINE.execute("SELECT " + expr);
        assertEquals(1, r.rowCount());
        return r.get(0, 0);
    }

    private static QueryException fails(String expr) {
        return assertThrows(QueryException.class, () -> ENGINE.execute("SELECT " + expr));
    }

    @Test
    void integerArithmetic() {
        assertEquals(7L, eval("1 + 2 * 3"));
        assertEquals(9L, eval("(1 + 2) * 3"));
        assertEquals(-4L, eval("1 - 5"));
        assertEquals(3L, eval("7 / 2"), "integer division truncates");
        assertEquals(-3L, eval("-7 / 2"));
        assertEquals(1L, eval("7 % 2"));
        assertEquals(5L, eval("- -5"));
        assertEquals(5L, eval("+5"));
    }

    @Test
    void mixedArithmeticIsDouble() {
        assertEquals(3.5, eval("7 / 2.0"));
        assertEquals(3.0, eval("1.5 * 2"));
        assertEquals(0.5, eval("2.5 % 1"));
    }

    @Test
    void overflowIsAnErrorNotWraparound() {
        assertEquals("Integer overflow in 9223372036854775807 + 1", fails("9223372036854775807 + 1").getMessage());
        assertTrue(fails("4611686018427387904 * 2").getMessage().startsWith("Integer overflow"));
    }

    @Test
    void divisionByZero() {
        assertEquals("Division by zero", fails("1 / 0").getMessage());
        assertEquals("Division by zero", fails("1 % 0").getMessage());
        assertEquals("Division by zero", fails("1.5 / 0").getMessage());
    }

    @Test
    void nullPropagates() {
        assertNull(eval("1 + NULL"));
        assertNull(eval("NULL * 2.5"));
        assertNull(eval("-NULL"));
        assertNull(eval("NULL = NULL"), "NULL is not equal to itself");
        assertNull(eval("1 < NULL"));
        assertNull(eval("'a' || NULL"));
        assertNull(eval("NULL / 0"), "NULL short-circuits before the divisor check");
    }

    @Test
    void isNull() {
        assertEquals(true, eval("NULL IS NULL"));
        assertEquals(false, eval("1 IS NULL"));
        assertEquals(true, eval("1 IS NOT NULL"));
        assertEquals(true, eval("(1 + NULL) IS NULL"));
    }

    @ParameterizedTest(name = "{0} AND {1} = {2}")
    @CsvSource({
            "TRUE, TRUE, TRUE", "TRUE, FALSE, FALSE", "TRUE, NULL, NULL",
            "FALSE, TRUE, FALSE", "FALSE, FALSE, FALSE", "FALSE, NULL, FALSE",
            "NULL, TRUE, NULL", "NULL, FALSE, FALSE", "NULL, NULL, NULL"})
    void andTruthTable(String a, String b, String expected) {
        assertEquals(bool(expected), eval(a + " AND " + b));
    }

    @ParameterizedTest(name = "{0} OR {1} = {2}")
    @CsvSource({
            "TRUE, TRUE, TRUE", "TRUE, FALSE, TRUE", "TRUE, NULL, TRUE",
            "FALSE, TRUE, TRUE", "FALSE, FALSE, FALSE", "FALSE, NULL, NULL",
            "NULL, TRUE, TRUE", "NULL, FALSE, NULL", "NULL, NULL, NULL"})
    void orTruthTable(String a, String b, String expected) {
        assertEquals(bool(expected), eval(a + " OR " + b));
    }

    @Test
    void notTruthTable() {
        assertEquals(false, eval("NOT TRUE"));
        assertEquals(true, eval("NOT FALSE"));
        assertNull(eval("NOT NULL"));
    }

    @Test
    void andShortCircuitsOnFalse() {
        assertEquals(false, eval("FALSE AND 1 / 0 = 1"));
        assertEquals(true, eval("TRUE OR 1 / 0 = 1"));
    }

    private static Boolean bool(String s) {
        return s.equals("NULL") ? null : Boolean.valueOf(s);
    }

    @Test
    void comparisons() {
        assertEquals(true, eval("1 = 1.0"));
        assertEquals(true, eval("2 > 1.5"));
        assertEquals(true, eval("'apple' < 'banana'"));
        assertEquals(true, eval("'a' <> 'b'"));
        assertEquals(true, eval("FALSE < TRUE"));
        assertEquals(true, eval("3 >= 3"));
        assertEquals(false, eval("3 <= 2"));
    }

    @Test
    void concatenation() {
        assertEquals("Hello, world", eval("'Hello, ' || 'world'"));
        assertEquals("v2", eval("'v' || 2"));
        assertEquals("x1.5true", eval("'x' || 1.5 || TRUE"));
    }

    @Test
    void typeErrorsAreCaughtBeforeRunning() {
        assertEquals("+ needs a number but got TEXT", fails("'a' + 1").getMessage());
        assertEquals("Cannot compare INT with TEXT using =", fails("1 = 'a'").getMessage());
        assertEquals("NOT needs BOOL but got INT", fails("NOT 5").getMessage());
        assertEquals("AND needs BOOL but got INT", fails("1 AND TRUE").getMessage());
        assertEquals("unary - needs a number but got BOOL", fails("-TRUE").getMessage());
    }

    @Test
    void scalarFunctions() {
        assertEquals("PUNE", eval("UPPER('Pune')"));
        assertEquals("pune", eval("lower('PUNE')"));
        assertEquals(5L, eval("LENGTH('मुंबई')"));
        assertEquals(5L, eval("ABS(-5)"));
        assertEquals(2.5, eval("ABS(-2.5)"));
        assertEquals(3.14, eval("ROUND(3.14159, 2)"));
        assertEquals(3.0, eval("ROUND(2.5)"));
        assertEquals(7L, eval("ROUND(7)"));
        // negative digits round to tens, hundreds...; found by the H2 differential test
        assertEquals(20L, eval("ROUND(15, -1)"));
        assertEquals(-20L, eval("ROUND(-15, -1)"));
        assertEquals(0L, eval("ROUND(4, -1)"));
        assertEquals(1200.0, eval("ROUND(1234.5, -2)"));
        assertEquals(0L, eval("ROUND(123, -1000000)"));
        assertEquals(2.5, eval("ROUND(2.5, 1000000)"));
        assertEquals("Integer overflow in ROUND", fails("ROUND(9223372036854775807, -1)").getMessage());
        assertEquals("x", eval("COALESCE(NULL, 'x', 'y')"));
        assertEquals(2.0, eval("COALESCE(NULL, 2, 3.5)"), "mixed numeric COALESCE is DOUBLE");
        assertNull(eval("COALESCE(NULL, NULL)"));
        assertNull(eval("UPPER(NULL)"));
    }

    @Test
    void textFunctions() {
        assertEquals("pune", eval("TRIM('  pune  ')"));
        assertEquals("\tpune", eval("TRIM(' \tpune')"), "only spaces are trimmed");
        assertEquals("", eval("TRIM('   ')"));
        assertEquals("ell", eval("SUBSTR('hello', 2, 3)"));
        assertEquals("llo", eval("SUBSTRING('hello', 3)"));
        assertEquals("he", eval("SUBSTR('hello', 0, 3)"), "positions before 1 use up the length");
        assertEquals("", eval("SUBSTR('hello', -5, 2)"));
        assertEquals("", eval("SUBSTR('hello', 9)"));
        assertEquals("hello", eval("SUBSTR('hello', 1, 9223372036854775807)"));
        assertEquals("ुंब", eval("SUBSTR('मुंबई', 2, 3)"), "counts characters like LENGTH");
        assertEquals("😀b", eval("SUBSTR('a😀b', 2)"), "a surrogate pair is one character");
        assertEquals("b-b", eval("REPLACE('a-a', 'a', 'b')"));
        assertEquals("abc", eval("REPLACE('abc', '', 'x')"));
        assertNull(eval("SUBSTR(NULL, 1)"));
        assertNull(eval("SUBSTR('abc', NULL)"));
        assertNull(eval("REPLACE('abc', 'b', NULL)"));
        assertNull(eval("TRIM(NULL)"));
    }

    @Test
    void nullIf() {
        assertNull(eval("NULLIF(1, 1)"));
        assertEquals(1L, eval("NULLIF(1, 2)"));
        assertNull(eval("NULLIF(2, 2.0)"), "INT and DOUBLE compare by value");
        assertEquals(2.0, eval("NULLIF(2, 3.5)"));
        assertNull(eval("NULLIF('', '')"));
        assertEquals("a", eval("NULLIF('a', NULL)"));
        assertNull(eval("NULLIF(NULL, 1)"));
        assertNull(eval("NULLIF(0.0, -0.0)"));
    }

    @Test
    void textFunctionErrors() {
        assertEquals("SUBSTR takes 2 or 3 arguments but got 1", fails("SUBSTR('a')").getMessage());
        assertEquals("SUBSTR start needs INT but got TEXT", fails("SUBSTR('abc', '1')").getMessage());
        assertEquals("SUBSTR length must not be negative, got -1", fails("SUBSTR('abc', 1, -1)").getMessage());
        assertEquals("REPLACE needs TEXT but got INT", fails("REPLACE('a', 1, 'b')").getMessage());
        assertEquals("NULLIF arguments must have the same type, got INT and TEXT", fails("NULLIF(1, 'a')").getMessage());
        assertEquals("TRIM takes 1 argument but got 0", fails("TRIM()").getMessage());
    }

    @Test
    void functionErrors() {
        assertEquals("Unknown function FOO", fails("foo(1)").getMessage());
        assertEquals("UPPER takes 1 argument but got 2", fails("UPPER('a', 'b')").getMessage());
        assertEquals("ROUND takes 1 or 2 arguments but got 3", fails("ROUND(1, 2, 3)").getMessage());
        assertEquals("COALESCE takes at least 1 argument but got 0", fails("COALESCE()").getMessage());
        assertEquals("UPPER needs TEXT but got INT", fails("UPPER(1)").getMessage());
        assertEquals("COALESCE arguments must have the same type, got INT and TEXT",
                fails("COALESCE(1, 'a')").getMessage());
        assertEquals("DISTINCT is only allowed in aggregate functions, not UPPER", fails("UPPER(DISTINCT 'a')").getMessage());
    }

    @Test
    void inList() {
        assertEquals(true, eval("2 IN (1, 2)"));
        assertEquals(false, eval("3 IN (1, 2)"));
        assertEquals(true, eval("1 IN (1, NULL)"));
        assertNull(eval("3 IN (1, NULL)"), "no match but a NULL in the list is unknown");
        assertNull(eval("NULL IN (1, 2)"));
        assertEquals(true, eval("3 NOT IN (1, 2)"));
        assertNull(eval("3 NOT IN (1, NULL)"), "the classic NOT IN trap");
        assertEquals(false, eval("1 NOT IN (1, NULL)"));
        assertEquals(true, eval("1 IN (1.0)"));
        assertEquals(true, eval("'b' IN ('a', 'b')"));
        assertEquals("Cannot compare INT with TEXT using IN", fails("1 IN ('a')").getMessage());
    }

    @Test
    void between() {
        assertEquals(true, eval("5 BETWEEN 1 AND 10"));
        assertEquals(true, eval("5 BETWEEN 5 AND 5"), "bounds are inclusive");
        assertEquals(false, eval("5 BETWEEN 10 AND 1"), "reversed bounds match nothing");
        assertEquals(true, eval("5 NOT BETWEEN 1 AND 3"));
        assertEquals(true, eval("'b' BETWEEN 'a' AND 'c'"));
        assertNull(eval("NULL BETWEEN 1 AND 2"));
        assertEquals(false, eval("5 BETWEEN NULL AND 3"), "5 <= 3 is false, so the AND is false");
        assertNull(eval("5 BETWEEN NULL AND 10"));
        assertEquals("Cannot compare INT with TEXT using >=", fails("1 BETWEEN 'a' AND 'b'").getMessage());
    }

    @Test
    void like() {
        assertEquals(true, eval("'hello' LIKE 'h%o'"));
        assertEquals(true, eval("'hello' LIKE 'h_llo'"));
        assertEquals(false, eval("'hello' LIKE 'h_lo'"));
        assertEquals(false, eval("'hello' LIKE 'H%'"), "case-sensitive");
        assertEquals(true, eval("'' LIKE '%'"));
        assertEquals(false, eval("'abc' LIKE ''"));
        assertEquals(true, eval("'a.c' LIKE 'a.c'"));
        assertEquals(false, eval("'abc' LIKE 'a.c'"), "dot is not a wildcard");
        assertEquals(true, eval("'a(b)*c' LIKE 'a(b)*%'"), "regex characters are literal");
        assertEquals(true, eval("'aXbXc' LIKE '%X%X%'"));
        assertEquals(false, eval("'aXbc' LIKE '%X%X%'"));
        assertEquals(true, eval("'मुंबई' LIKE '_____'"), "_ is one character, counted in code points");
        assertEquals(true, eval("'a' NOT LIKE 'b'"));
        assertNull(eval("NULL LIKE 'a'"));
        assertNull(eval("'a' LIKE NULL"));
        assertEquals("LIKE needs TEXT but got INT", fails("1 LIKE 'a'").getMessage());
    }

    @Test
    void likeWorstCaseIsFast() {
        String text = "a".repeat(20_000);
        String pattern = "%a".repeat(200) + "b";
        long start = System.nanoTime();
        assertEquals(false, eval("'" + text + "' LIKE '" + pattern + "'"));
        assertTrue(System.nanoTime() - start < 5_000_000_000L, "no exponential backtracking");
    }

    @Test
    void searchedCase() {
        assertEquals("b", eval("CASE WHEN 1 > 2 THEN 'a' ELSE 'b' END"));
        assertEquals("first", eval("CASE WHEN TRUE THEN 'first' WHEN TRUE THEN 'second' END"));
        assertNull(eval("CASE WHEN FALSE THEN 'a' END"), "no ELSE means NULL");
        assertEquals("else", eval("CASE WHEN NULL THEN 'a' ELSE 'else' END"), "NULL condition is not true");
    }

    @Test
    void simpleCase() {
        assertEquals("two", eval("CASE 2 WHEN 1 THEN 'one' WHEN 2 THEN 'two' END"));
        assertEquals("two", eval("CASE 2.0 WHEN 1 THEN 'one' WHEN 2 THEN 'two' END"));
        assertEquals(0L, eval("CASE NULL WHEN NULL THEN 1 ELSE 0 END"), "NULL never matches");
    }

    @Test
    void caseTypes() {
        assertEquals(1.0, eval("CASE WHEN TRUE THEN 1 ELSE 2.5 END"), "INT and DOUBLE results give DOUBLE");
        assertEquals(1L, eval("CASE WHEN TRUE THEN 1 ELSE NULL END"));
        assertEquals("CASE results must have the same type, got INT and TEXT",
                fails("CASE WHEN TRUE THEN 1 ELSE 'x' END").getMessage());
        assertEquals("WHEN needs BOOL but got INT", fails("CASE WHEN 1 THEN 1 END").getMessage());
        assertEquals("Cannot compare INT with TEXT using CASE", fails("CASE 1 WHEN 'a' THEN 1 END").getMessage());
    }

    @Test
    void caseOnlyEvaluatesTheChosenBranch() {
        assertEquals(1L, eval("CASE WHEN TRUE THEN 1 ELSE 1 / 0 END"));
        assertEquals(1L, eval("CASE WHEN 1 = 1 THEN 1 WHEN 1 / 0 = 1 THEN 2 END"));
    }

    @Test
    void columnNeedsATable() {
        assertEquals("Unknown column 'x'", fails("x").getMessage());
    }

    @Test
    void outputNamesAndTypes() {
        QueryResult r = ENGINE.execute("SELECT 1 + 1 AS two, 2.5, 'a' || 'b', NULL");
        assertEquals(List.of("two", "2.5", "('a' || 'b')", "NULL"), r.columns());
        assertEquals(java.util.Arrays.asList(
                com.minisql.types.DataType.INT, com.minisql.types.DataType.DOUBLE,
                com.minisql.types.DataType.TEXT, null), r.types());
    }
}
