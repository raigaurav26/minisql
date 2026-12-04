package com.minisql.ast;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Helpers for printing names and lists back to SQL. */
final class Names {

    private static final Pattern PLAIN = Pattern.compile("[a-z_][a-z0-9_$]*");

    private Names() {
    }

    /** Prints a name bare when that reads back the same, otherwise in double quotes. */
    static String quote(String name) {
        if (PLAIN.matcher(name).matches() && !isKeyword(name)) {
            return name;
        }
        return "\"" + name.replace("\"", "\"\"") + "\"";
    }

    static String join(List<? extends Expr> exprs) {
        return exprs.stream().map(Expr::toSql).collect(Collectors.joining(", "));
    }

    private static boolean isKeyword(String name) {
        try {
            return com.minisql.lexer.TokenType.valueOf(name.toUpperCase(Locale.ROOT)).isKeyword();
        } catch (IllegalArgumentException notAKeyword) {
            return false;
        }
    }
}
