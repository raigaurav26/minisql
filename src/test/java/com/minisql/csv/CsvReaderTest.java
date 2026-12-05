package com.minisql.csv;

import com.minisql.error.CsvFormatException;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CsvReaderTest {

    private static List<List<String>> read(String text) throws IOException {
        List<List<String>> out = new ArrayList<>();
        try (CsvReader r = new CsvReader(new StringReader(text), "test.csv")) {
            List<String> rec;
            while ((rec = r.next()) != null) {
                out.add(rec);
            }
        }
        return out;
    }

    private static List<String> row(String... fields) {
        return Arrays.asList(fields);
    }

    @Test
    void simpleRecords() throws IOException {
        assertEquals(List.of(row("a", "b"), row("1", "2")), read("a,b\n1,2\n"));
    }

    @Test
    void noTrailingNewline() throws IOException {
        assertEquals(List.of(row("a", "b"), row("1", "2")), read("a,b\n1,2"));
    }

    @Test
    void allLineEndings() throws IOException {
        assertEquals(List.of(row("a"), row("b"), row("c"), row("d")), read("a\r\nb\rc\nd"));
    }

    @Test
    void emptyInput() throws IOException {
        assertEquals(List.of(), read(""));
        assertEquals(List.of(), read("\n\n\r\n"));
    }

    @Test
    void blankLinesAreSkipped() throws IOException {
        assertEquals(List.of(row("a"), row("b")), read("a\n\n\nb\n"));
    }

    @Test
    void byteOrderMarkIsIgnored() throws IOException {
        assertEquals(List.of(row("id", "name")), read("﻿id,name"));
    }

    @Test
    void emptyUnquotedFieldIsNullAndQuotedEmptyIsEmptyString() throws IOException {
        assertEquals(List.of(row(null, "", null)), read(",\"\","));
    }

    @Test
    void quotedFieldsWithCommasQuotesAndNewlines() throws IOException {
        List<List<String>> rows = read("\"Sharma, Ananya\",\"27\"\" monitor\",\"line1\nline2\"\nx,y,z");
        assertEquals(row("Sharma, Ananya", "27\" monitor", "line1\nline2"), rows.get(0));
        assertEquals(row("x", "y", "z"), rows.get(1));
    }

    @Test
    void crlfInsideQuotesBecomesNewline() throws IOException {
        assertEquals(row("a\nb"), read("\"a\r\nb\"").get(0));
    }

    @Test
    void spacesAreKept() throws IOException {
        assertEquals(row(" a ", "b "), read(" a ,b ").get(0));
    }

    @Test
    void unicode() throws IOException {
        assertEquals(row("मुंबई", "₹499"), read("मुंबई,₹499").get(0));
    }

    @Test
    void recordLineAccountsForMultilineFields() throws IOException {
        try (CsvReader r = new CsvReader(new StringReader("h\n\"a\nb\"\n\nc"), "t.csv")) {
            r.next();
            assertEquals(1, r.recordLine());
            r.next();
            assertEquals(2, r.recordLine());
            r.next();
            assertEquals(5, r.recordLine());
            assertNull(r.next());
        }
    }

    @Test
    void unclosedQuoteReportsWhereItOpened() {
        CsvFormatException e = assertThrows(CsvFormatException.class, () -> read("a\n\"open,\nmore\n"));
        assertEquals(2, e.line());
        assertEquals("test.csv, line 2: Quoted field is never closed", e.getMessage());
    }

    @Test
    void textAfterClosingQuoteIsRejected() {
        CsvFormatException e = assertThrows(CsvFormatException.class, () -> read("\"abc\"def"));
        assertTrue(e.getMessage().contains("after closing quote"));
    }

    @Test
    void quoteInsideUnquotedFieldIsRejected() {
        CsvFormatException e = assertThrows(CsvFormatException.class, () -> read("ab\"c"));
        assertTrue(e.getMessage().contains("Quote inside an unquoted field"));
    }
}
