package com.minisql.error;

/**
 * Raised when a SQL string cannot be tokenized or parsed.
 *
 * <p>The message points at the exact spot in the query, for example:
 * <pre>
 * Unterminated string literal at line 1, column 27
 *   SELECT name FROM users WHERE city = 'Pune
 *                                       ^
 * </pre>
 */
public class SqlSyntaxException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final String reason;
    private final int line;
    private final int column;

    public SqlSyntaxException(String reason, String sql, int offset, int line, int column) {
        super(format(reason, sql, offset, line, column));
        this.reason = reason;
        this.line = line;
        this.column = column;
    }

    /** The error without the location and snippet. */
    public String reason() {
        return reason;
    }

    /** 1-based line of the error. */
    public int line() {
        return line;
    }

    /** 1-based column of the error. */
    public int column() {
        return column;
    }

    private static String format(String reason, String sql, int offset, int line, int column) {
        StringBuilder sb = new StringBuilder();
        sb.append(reason).append(" at line ").append(line).append(", column ").append(column);
        if (sql == null) {
            return sb.toString();
        }
        int start = offset;
        while (start > 0 && sql.charAt(start - 1) != '\n') {
            start--;
        }
        int end = Math.min(offset, sql.length());
        while (end < sql.length() && sql.charAt(end) != '\n') {
            end++;
        }
        String lineText = sql.substring(start, end);
        sb.append('\n').append("  ").append(lineText).append('\n').append("  ");
        for (int i = start; i < offset && i < end; i++) {
            sb.append(sql.charAt(i) == '\t' ? '\t' : ' ');
        }
        sb.append('^');
        return sb.toString();
    }
}
