package com.minisql.csv;

import java.io.IOException;
import java.io.Writer;
import java.util.List;

/**
 * Writes RFC 4180 records that {@link CsvReader} reads back unchanged. A {@code null} field is
 * written as an empty unquoted field (read back as NULL); an empty string is written as {@code ""}.
 * Fields with commas, quotes, line breaks or surrounding spaces are quoted.
 *
 * <p>A record made of a single NULL would be a blank line, which readers skip, so callers must not
 * write one.
 */
public final class CsvWriter {

    private final Writer out;

    public CsvWriter(Writer out) {
        this.out = out;
    }

    public void write(List<String> fields) throws IOException {
        if (fields.size() == 1 && fields.get(0) == null) {
            throw new IllegalArgumentException("A record of one NULL field cannot be written; it would read back as a blank line");
        }
        for (int i = 0; i < fields.size(); i++) {
            if (i > 0) {
                out.write(',');
            }
            out.write(field(fields.get(i)));
        }
        out.write('\n');
    }

    /** One field, quoted when it has to be. */
    public static String field(String value) {
        if (value == null) {
            return "";
        }
        if (needsQuotes(value)) {
            return "\"" + value.replace("\"", "\"\"") + "\"";
        }
        return value;
    }

    private static boolean needsQuotes(String value) {
        if (value.isEmpty() || !value.strip().equals(value)) {
            return true;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == ',' || c == '"' || c == '\n' || c == '\r') {
                return true;
            }
        }
        return false;
    }
}
