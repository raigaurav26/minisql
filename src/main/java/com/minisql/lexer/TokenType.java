package com.minisql.lexer;

/** Every kind of token the lexer can produce. */
public enum TokenType {
    // Literals and names
    IDENTIFIER,
    QUOTED_IDENTIFIER,
    INTEGER,
    DECIMAL,
    STRING,

    // Keywords
    SELECT, DISTINCT, FROM, WHERE, GROUP, BY, HAVING, ORDER, ASC, DESC, LIMIT, OFFSET,
    AS, AND, OR, NOT, IN, IS, NULL, LIKE, BETWEEN, TRUE, FALSE,
    JOIN, INNER, LEFT, OUTER, CROSS, ON,
    CASE, WHEN, THEN, ELSE, END,
    EXISTS, EXPLAIN, CREATE, TABLE, INSERT, INTO, VALUES, WITH,

    // Operators
    EQ,          // =
    NOT_EQ,      // <> or !=
    LT,          // <
    LT_EQ,       // <=
    GT,          // >
    GT_EQ,       // >=
    PLUS,        // +
    MINUS,       // -
    STAR,        // *
    SLASH,       // /
    PERCENT,     // %
    CONCAT,      // ||

    // Punctuation
    COMMA,
    DOT,
    SEMICOLON,
    LPAREN,
    RPAREN,

    EOF;

    /** True for SQL keywords such as SELECT or WHERE. */
    public boolean isKeyword() {
        return ordinal() >= SELECT.ordinal() && ordinal() <= WITH.ordinal();
    }
}
