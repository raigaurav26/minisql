package com.minisql.types;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;

class ValuesTest {

    @Test
    void typeOf() {
        assertEquals(DataType.INT, Values.typeOf(1L));
        assertEquals(DataType.DOUBLE, Values.typeOf(1.5));
        assertEquals(DataType.TEXT, Values.typeOf("x"));
        assertEquals(DataType.BOOL, Values.typeOf(true));
        assertThrows(IllegalArgumentException.class, () -> Values.typeOf(null));
        assertThrows(IllegalArgumentException.class, () -> Values.typeOf(1));
    }

    @Test
    void literalsBecomeRuntimeValues() {
        assertEquals(2.5, Values.fromLiteral(new BigDecimal("2.5")));
        assertEquals(7L, Values.fromLiteral(7L));
        assertNull(Values.fromLiteral(null));
    }

    @Test
    void compareSameTypes() {
        assertTrue(Values.compare(1L, 2L) < 0);
        assertTrue(Values.compare(2.5, 1.5) > 0);
        assertTrue(Values.compare("apple", "banana") < 0);
        assertTrue(Values.compare(false, true) < 0);
        assertEquals(0, Values.compare("x", "x"));
    }

    @Test
    void intAndDoubleCompareByValue() {
        assertTrue(Values.equal(1L, 1.0));
        assertTrue(Values.compare(1L, 1.5) < 0);
        assertTrue(Values.compare(2.0, 1L) > 0);
    }

    @Test
    void largeLongsAreNotRoundedThroughDouble() {
        long big = 9_007_199_254_740_993L; // 2^53 + 1, not exactly representable as a double
        assertTrue(Values.compare(big, (double) (big - 1)) > 0);
        assertTrue(Values.compare(Long.MAX_VALUE, Double.POSITIVE_INFINITY) < 0);
    }

    @Test
    void mismatchedTypesFail() {
        TypeMismatchException e = assertThrows(TypeMismatchException.class, () -> Values.compare("1", 1L));
        assertEquals("Cannot compare TEXT with INT", e.getMessage());
        assertThrows(TypeMismatchException.class, () -> Values.compare(true, 1L));
    }

    @Test
    void nullIsNotComparable() {
        assertThrows(IllegalArgumentException.class, () -> Values.compare(null, 1L));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "42", "-7", "+3", "9223372036854775807"})
    void integers(String s) {
        assertTrue(Values.isInteger(s));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "1.0", "1e3", "abc", "9223372036854775808", "0x10", " 1"})
    void notIntegers(String s) {
        assertFalse(Values.isInteger(s));
    }

    @ParameterizedTest
    @ValueSource(strings = {"1", "1.5", "-0.25", ".5", "5.", "1e3", "2.5E-4"})
    void decimals(String s) {
        assertTrue(Values.isDecimal(s));
    }

    @ParameterizedTest
    @ValueSource(strings = {"NaN", "Infinity", "1d", "1f", "0x1p3", "1,000", "e3", ".", "-"})
    void notDecimals(String s) {
        assertFalse(Values.isDecimal(s));
    }

    @Test
    void parse() {
        assertEquals(42L, Values.parse(" 42 ", DataType.INT));
        assertEquals(2.5, Values.parse("2.5", DataType.DOUBLE));
        assertEquals(true, Values.parse("TRUE", DataType.BOOL));
        assertEquals(" kept ", Values.parse(" kept ", DataType.TEXT));
        assertThrows(IllegalArgumentException.class, () -> Values.parse("x", DataType.INT));
        assertThrows(IllegalArgumentException.class, () -> Values.parse("yes", DataType.BOOL));
    }

    @Test
    void display() {
        assertEquals("NULL", Values.display(null));
        assertEquals("3.0", Values.display(3.0));
        assertEquals("2.75", Values.display(2.75));
        assertEquals("1.0E20", Values.display(1e20));
        assertEquals("5", Values.display(5L));
        assertEquals("true", Values.display(true));
    }

    @Test
    void typeNames() {
        assertEquals(DataType.INT, DataType.fromName("Integer"));
        assertEquals(DataType.DOUBLE, DataType.fromName("decimal"));
        assertEquals(DataType.TEXT, DataType.fromName(" varchar "));
        assertEquals(DataType.BOOL, DataType.fromName("boolean"));
        assertThrows(IllegalArgumentException.class, () -> DataType.fromName("date"));
        assertTrue(DataType.INT.isNumeric());
        assertFalse(DataType.TEXT.isNumeric());
    }
}
