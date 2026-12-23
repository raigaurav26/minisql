package com.minisql.shell;

import java.util.ArrayList;
import java.util.List;

/**
 * Collects typed lines and splits them into statements at semicolons. A semicolon inside a
 * string ({@code 'a;b'}), a quoted name ({@code "a;b"}) or a comment does not end a statement,
 * so a statement can span many lines and a line can hold several statements.
 */
public final class StatementSplitter {

    private final StringBuilder pending = new StringBuilder();

    /** Adds a line and returns the statements it completed, without their semicolons. */
    public List<String> add(String line) {
        pending.append(line).append('\n');
        List<String> done = new ArrayList<>();
        int start = 0;
        int i = 0;
        String text = pending.toString();
        while (i < text.length()) {
            char c = text.charAt(i);
            if (c == '\'' || c == '"') {
                int close = text.indexOf(c, i + 1);
                if (close < 0) {
                    break; // the string continues on the next line
                }
                i = close + 1; // a doubled quote is just two strings in a row here
            } else if (c == '-' && i + 1 < text.length() && text.charAt(i + 1) == '-') {
                int end = text.indexOf('\n', i);
                i = end < 0 ? text.length() : end + 1;
            } else if (c == '/' && i + 1 < text.length() && text.charAt(i + 1) == '*') {
                int end = text.indexOf("*/", i + 2);
                if (end < 0) {
                    break; // the comment continues on the next line
                }
                i = end + 2;
            } else if (c == ';') {
                String statement = text.substring(start, i).strip();
                if (!isBlank(statement)) {
                    done.add(statement);
                }
                start = i + 1;
                i++;
            } else {
                i++;
            }
        }
        pending.delete(0, start);
        if (isBlank(pending.toString())) {
            pending.setLength(0);
        }
        return done;
    }

    /** True when a statement has been started but not yet ended with a semicolon. */
    public boolean hasPending() {
        return !pending.isEmpty();
    }

    /** The unfinished statement, if any, and forgets it. */
    public String flush() {
        String rest = pending.toString().strip();
        pending.setLength(0);
        return isBlank(rest) ? "" : rest;
    }

    /** Blank, or nothing but comments. */
    private static boolean isBlank(String sql) {
        String s = sql.strip();
        while (!s.isEmpty()) {
            if (s.startsWith("--")) {
                int end = s.indexOf('\n');
                s = end < 0 ? "" : s.substring(end + 1).strip();
            } else if (s.startsWith("/*") && s.indexOf("*/", 2) >= 0) {
                s = s.substring(s.indexOf("*/", 2) + 2).strip();
            } else {
                return false;
            }
        }
        return true;
    }
}
