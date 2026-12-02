package com.minisql.lexer;

import com.minisql.error.SqlSyntaxException;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Hand-written single-pass SQL tokenizer.
 *
 * <p>Supports:
 * <ul>
 *   <li>case-insensitive keywords and identifiers ({@code select}, {@code SeLeCt})</li>
 *   <li>double-quoted identifiers with {@code ""} as an escaped quote ({@code "order"}, {@code "a""b"})</li>
 *   <li>single-quoted strings with {@code ''} as an escaped quote ({@code 'it''s'})</li>
 *   <li>integers, decimals and exponents ({@code 42}, {@code 3.14}, {@code .5}, {@code 1e3})</li>
 *   <li>{@code --} line comments and {@code /* ... *&#47;} block comments</li>
 *   <li>line and column tracking for error messages</li>
 * </ul>
 *
 * <p>A minus sign is always its own token. The parser decides whether it is unary or binary.
 */
public final class Lexer {

    private static final Map<String, TokenType> KEYWORDS = new HashMap<>();

    static {
        for (TokenType t : TokenType.values()) {
            if (t.isKeyword()) {
                KEYWORDS.put(t.name(), t);
            }
        }
    }

    private final String sql;
    private int pos;
    private int line = 1;
    private int lineStart;

    private Lexer(String sql) {
        this.sql = sql;
    }

    /** Tokenizes the whole string. The returned list always ends with an EOF token. */
    public static List<Token> tokenize(String sql) {
        if (sql == null) {
            throw new IllegalArgumentException("sql must not be null");
        }
        return new Lexer(sql).run();
    }

    private List<Token> run() {
        List<Token> tokens = new ArrayList<>();
        while (true) {
            skipWhitespaceAndComments();
            if (pos >= sql.length()) {
                tokens.add(new Token(TokenType.EOF, "", null, pos, line, column(pos)));
                return tokens;
            }
            tokens.add(next());
        }
    }

    private Token next() {
        int start = pos;
        int startLine = line;
        int startCol = column(pos);
        char c = sql.charAt(pos);

        if (isIdentifierStart(c)) {
            return word(start, startLine, startCol);
        }
        if (isDigit(c) || (c == '.' && isDigit(peek(1)))) {
            return number(start, startLine, startCol);
        }
        if (c == '\'') {
            return string(start, startLine, startCol);
        }
        if (c == '"') {
            return quotedIdentifier(start, startLine, startCol);
        }
        return symbol(start, startLine, startCol);
    }

    private Token word(int start, int startLine, int startCol) {
        while (pos < sql.length() && isIdentifierPart(sql.charAt(pos))) {
            pos++;
        }
        String text = sql.substring(start, pos);
        TokenType keyword = KEYWORDS.get(text.toUpperCase(Locale.ROOT));
        TokenType type = keyword != null ? keyword : TokenType.IDENTIFIER;
        return new Token(type, text, text, start, startLine, startCol);
    }

    private Token number(int start, int startLine, int startCol) {
        boolean decimal = false;
        while (isDigit(peek(0))) {
            pos++;
        }
        if (peek(0) == '.') {
            decimal = true;
            pos++;
            while (isDigit(peek(0))) {
                pos++;
            }
        }
        if (peek(0) == 'e' || peek(0) == 'E') {
            int save = pos;
            pos++;
            if (peek(0) == '+' || peek(0) == '-') {
                pos++;
            }
            if (!isDigit(peek(0))) {
                throw error("Malformed exponent in number", save);
            }
            while (isDigit(peek(0))) {
                pos++;
            }
            decimal = true;
        }
        if (isIdentifierStart(peek(0))) {
            throw error("Unexpected character '" + peek(0) + "' after number", pos);
        }
        String text = sql.substring(start, pos);
        if (!decimal) {
            try {
                return new Token(TokenType.INTEGER, text, Long.parseLong(text), start, startLine, startCol);
            } catch (NumberFormatException tooBig) {
                // Falls through: integers that do not fit in a long become decimals.
            }
        }
        return new Token(TokenType.DECIMAL, text, new BigDecimal(text), start, startLine, startCol);
    }

    private Token string(int start, int startLine, int startCol) {
        String value = quoted('\'', start, "Unterminated string literal");
        return new Token(TokenType.STRING, sql.substring(start, pos), value, start, startLine, startCol);
    }

    private Token quotedIdentifier(int start, int startLine, int startCol) {
        String value = quoted('"', start, "Unterminated quoted identifier");
        if (value.isEmpty()) {
            throw error("Empty quoted identifier", start);
        }
        return new Token(TokenType.QUOTED_IDENTIFIER, sql.substring(start, pos), value, start, startLine, startCol);
    }

    /** Reads a quoted run where a doubled quote stands for one quote character. */
    private String quoted(char quote, int start, String unterminatedMessage) {
        StringBuilder value = new StringBuilder();
        pos++; // opening quote
        while (true) {
            if (pos >= sql.length()) {
                throw error(unterminatedMessage, start);
            }
            char c = sql.charAt(pos);
            if (c == quote) {
                if (peek(1) == quote) {
                    value.append(quote);
                    pos += 2;
                    continue;
                }
                pos++; // closing quote
                return value.toString();
            }
            if (c == '\n') {
                newLine(pos);
            }
            value.append(c);
            pos++;
        }
    }

    private Token symbol(int start, int startLine, int startCol) {
        char c = sql.charAt(pos);
        char n = peek(1);
        TokenType type;
        int length = 1;
        switch (c) {
            case '=' -> type = TokenType.EQ;
            case '<' -> {
                if (n == '=') {
                    type = TokenType.LT_EQ;
                    length = 2;
                } else if (n == '>') {
                    type = TokenType.NOT_EQ;
                    length = 2;
                } else {
                    type = TokenType.LT;
                }
            }
            case '>' -> {
                if (n == '=') {
                    type = TokenType.GT_EQ;
                    length = 2;
                } else {
                    type = TokenType.GT;
                }
            }
            case '!' -> {
                if (n != '=') {
                    throw error("Unexpected character '!'", pos);
                }
                type = TokenType.NOT_EQ;
                length = 2;
            }
            case '|' -> {
                if (n != '|') {
                    throw error("Unexpected character '|' (did you mean '||'?)", pos);
                }
                type = TokenType.CONCAT;
                length = 2;
            }
            case '+' -> type = TokenType.PLUS;
            case '-' -> type = TokenType.MINUS;
            case '*' -> type = TokenType.STAR;
            case '/' -> type = TokenType.SLASH;
            case '%' -> type = TokenType.PERCENT;
            case ',' -> type = TokenType.COMMA;
            case '.' -> type = TokenType.DOT;
            case ';' -> type = TokenType.SEMICOLON;
            case '(' -> type = TokenType.LPAREN;
            case ')' -> type = TokenType.RPAREN;
            default -> throw error("Unexpected character '" + printable(c) + "'", pos);
        }
        pos += length;
        return new Token(type, sql.substring(start, pos), null, start, startLine, startCol);
    }

    private void skipWhitespaceAndComments() {
        while (pos < sql.length()) {
            char c = sql.charAt(pos);
            if (c == '\n') {
                pos++;
                newLine(pos - 1);
            } else if (Character.isWhitespace(c)) {
                pos++;
            } else if (c == '-' && peek(1) == '-') {
                while (pos < sql.length() && sql.charAt(pos) != '\n') {
                    pos++;
                }
            } else if (c == '/' && peek(1) == '*') {
                int start = pos;
                pos += 2;
                while (!(peek(0) == '*' && peek(1) == '/')) {
                    if (pos >= sql.length()) {
                        throw error("Unterminated block comment", start);
                    }
                    if (sql.charAt(pos) == '\n') {
                        newLine(pos);
                    }
                    pos++;
                }
                pos += 2;
            } else {
                return;
            }
        }
    }

    private void newLine(int newlineOffset) {
        line++;
        lineStart = newlineOffset + 1;
    }

    private char peek(int ahead) {
        int i = pos + ahead;
        return i < sql.length() ? sql.charAt(i) : '\0';
    }

    private int column(int offset) {
        return offset - lineStart + 1;
    }

    /** Builds an error for an offset, working out its line and column from the source. */
    private SqlSyntaxException error(String reason, int offset) {
        int errLine = 1;
        int errLineStart = 0;
        for (int i = 0; i < offset && i < sql.length(); i++) {
            if (sql.charAt(i) == '\n') {
                errLine++;
                errLineStart = i + 1;
            }
        }
        return new SqlSyntaxException(reason, sql, offset, errLine, offset - errLineStart + 1);
    }

    private static boolean isIdentifierStart(char c) {
        return Character.isLetter(c) || c == '_';
    }

    private static boolean isIdentifierPart(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '$';
    }

    private static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }

    private static String printable(char c) {
        return Character.isISOControl(c) ? String.format("\\u%04x", (int) c) : String.valueOf(c);
    }
}
