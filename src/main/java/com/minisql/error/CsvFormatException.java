package com.minisql.error;

/** A CSV file that cannot be read, with the file and 1-based line where the problem is. */
public class CsvFormatException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final int line;

    public CsvFormatException(String source, int line, String reason) {
        super(source + ", line " + line + ": " + reason);
        this.line = line;
    }

    public int line() {
        return line;
    }
}
