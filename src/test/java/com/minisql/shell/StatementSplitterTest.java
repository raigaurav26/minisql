package com.minisql.shell;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class StatementSplitterTest {

    @Test
    void oneStatementPerLine() {
        StatementSplitter s = new StatementSplitter();
        assertEquals(List.of("SELECT 1"), s.add("SELECT 1;"));
        assertFalse(s.hasPending());
    }

    @Test
    void statementsSpanLines() {
        StatementSplitter s = new StatementSplitter();
        assertEquals(List.of(), s.add("SELECT name"));
        assertTrue(s.hasPending());
        assertEquals(List.of(), s.add("FROM customers"));
        assertEquals(List.of("SELECT name\nFROM customers\nWHERE id = 1"), s.add("WHERE id = 1;"));
        assertFalse(s.hasPending());
    }

    @Test
    void severalStatementsOnOneLine() {
        StatementSplitter s = new StatementSplitter();
        assertEquals(List.of("SELECT 1", "SELECT 2"), s.add("SELECT 1; SELECT 2; SELECT"));
        assertEquals(List.of("SELECT\n3"), s.add("3;"));
    }

    @Test
    void semicolonsInsideStringsNamesAndCommentsDoNotSplit() {
        StatementSplitter s = new StatementSplitter();
        assertEquals(List.of("SELECT 'a;b', 'it''s;' AS \"x;y\""), s.add("SELECT 'a;b', 'it''s;' AS \"x;y\";"));
        assertEquals(List.of(), s.add("SELECT 1 -- not the end;"));
        assertEquals(List.of("SELECT 1 -- not the end;\n+ 1"), s.add("+ 1;"));
        assertEquals(List.of("SELECT /* ; */ 2"), s.add("SELECT /* ; */ 2;"));
    }

    @Test
    void stringsAndCommentsCanSpanLines() {
        StatementSplitter s = new StatementSplitter();
        assertEquals(List.of(), s.add("SELECT 'two;"));
        assertEquals(List.of("SELECT 'two;\nlines'"), s.add("lines';"));
        assertEquals(List.of(), s.add("SELECT /* a;"));
        assertEquals(List.of("SELECT /* a;\nb */ 1"), s.add("b */ 1;"));
    }

    @Test
    void blankStatementsAndCommentsAreIgnored() {
        StatementSplitter s = new StatementSplitter();
        assertEquals(List.of(), s.add(";;  ;"));
        assertEquals(List.of(), s.add("-- just a comment"));
        assertFalse(s.hasPending());
        assertEquals(List.of(), s.add(""));
        assertFalse(s.hasPending());
    }

    @Test
    void flushReturnsTheUnfinishedStatement() {
        StatementSplitter s = new StatementSplitter();
        s.add("SELECT 1");
        assertEquals("SELECT 1", s.flush());
        assertFalse(s.hasPending());
        assertEquals("", s.flush());
    }
}
