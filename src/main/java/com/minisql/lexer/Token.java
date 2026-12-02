package com.minisql.lexer;

import java.math.BigDecimal;
import java.util.Objects;

/**
 * One token of a SQL string.
 *
 * @param type   what kind of token this is
 * @param text   the exact characters from the source
 * @param value  the decoded value: a {@link Long} for INTEGER, a {@link BigDecimal} for DECIMAL,
 *               the unescaped {@link String} for STRING and QUOTED_IDENTIFIER, the name as written
 *               for IDENTIFIER and keywords, and {@code null} for everything else
 * @param offset 0-based index of the first character in the source
 * @param line   1-based line number
 * @param column 1-based column number
 */
public record Token(TokenType type, String text, Object value, int offset, int line, int column) {

    public Token {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(text, "text");
    }

    public boolean is(TokenType expected) {
        return type == expected;
    }

    /** Name of an identifier: case-folded to lower case unless it was quoted. */
    public String name() {
        return switch (type) {
            case IDENTIFIER -> text.toLowerCase(java.util.Locale.ROOT);
            case QUOTED_IDENTIFIER -> (String) value;
            default -> throw new IllegalStateException(type + " is not an identifier");
        };
    }

    @Override
    public String toString() {
        return type == TokenType.EOF ? "EOF" : type + "(" + text + ")@" + line + ":" + column;
    }
}
