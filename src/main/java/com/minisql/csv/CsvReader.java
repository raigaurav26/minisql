package com.minisql.csv;

import com.minisql.error.CsvFormatException;

import java.io.IOException;
import java.io.Reader;
import java.util.ArrayList;
import java.util.List;

/**
 * Streaming RFC 4180 CSV reader.
 *
 * <ul>
 *   <li>Fields are separated by commas; records end with {@code \n}, {@code \r\n} or {@code \r}.</li>
 *   <li>Quoted fields may hold commas, line breaks and {@code ""} for a literal quote.</li>
 *   <li>An empty unquoted field is returned as {@code null} (SQL NULL); a quoted empty field
 *       {@code ""} is returned as the empty string.</li>
 *   <li>A UTF-8 byte order mark at the start is ignored, and so are blank lines.</li>
 * </ul>
 */
public final class CsvReader implements AutoCloseable {

    private static final int EOF = -1;

    private final Reader in;
    private final String source;
    private int peeked = Integer.MIN_VALUE;
    private int line = 1;
    private int recordLine;
    private boolean first = true;

    /**
     * @param in     characters to read; the reader is closed by {@link #close()}
     * @param source name used in error messages, usually the file name
     */
    public CsvReader(Reader in, String source) {
        this.in = in;
        this.source = source;
    }

    /** Line on which the record most recently returned by {@link #next()} started. */
    public int recordLine() {
        return recordLine;
    }

    /** Next record, or {@code null} at end of input. */
    public List<String> next() throws IOException {
        if (first) {
            first = false;
            if (peek() == '﻿') {
                read();
            }
        }
        while (peek() == '\n' || peek() == '\r') {
            readLineBreak();
        }
        if (peek() == EOF) {
            return null;
        }
        recordLine = line;
        List<String> fields = new ArrayList<>();
        while (true) {
            fields.add(field());
            int c = peek();
            if (c == ',') {
                read();
            } else if (c == '\n' || c == '\r') {
                readLineBreak();
                return fields;
            } else if (c == EOF) {
                return fields;
            } else {
                throw new IllegalStateException("unreachable: " + (char) c);
            }
        }
    }

    private String field() throws IOException {
        if (peek() == '"') {
            return quotedField();
        }
        StringBuilder sb = new StringBuilder();
        while (true) {
            int c = peek();
            if (c == ',' || c == '\n' || c == '\r' || c == EOF) {
                return sb.isEmpty() ? null : sb.toString();
            }
            if (c == '"') {
                throw new CsvFormatException(source, line, "Quote inside an unquoted field (wrap the field in quotes and double the quote)");
            }
            sb.append((char) read());
        }
    }

    private String quotedField() throws IOException {
        int startLine = line;
        read(); // opening quote
        StringBuilder sb = new StringBuilder();
        while (true) {
            int c = peek();
            if (c == EOF) {
                throw new CsvFormatException(source, startLine, "Quoted field is never closed");
            }
            if (c == '"') {
                read();
                if (peek() == '"') {
                    sb.append((char) read());
                    continue;
                }
                int after = peek();
                if (after != ',' && after != '\n' && after != '\r' && after != EOF) {
                    throw new CsvFormatException(source, line, "Unexpected character after closing quote");
                }
                return sb.toString();
            }
            if (c == '\r' || c == '\n') {
                readLineBreak();
                sb.append('\n');
                continue;
            }
            sb.append((char) read());
        }
    }

    private void readLineBreak() throws IOException {
        if (read() == '\r' && peek() == '\n') {
            read();
        }
        line++;
    }

    private int peek() throws IOException {
        if (peeked == Integer.MIN_VALUE) {
            peeked = in.read();
        }
        return peeked;
    }

    private int read() throws IOException {
        int c = peek();
        peeked = Integer.MIN_VALUE;
        return c;
    }

    @Override
    public void close() throws IOException {
        in.close();
    }
}
