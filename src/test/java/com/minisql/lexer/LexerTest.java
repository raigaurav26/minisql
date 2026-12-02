package com.minisql.lexer;

import com.minisql.error.SqlSyntaxException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.util.List;

import static com.minisql.lexer.TokenType.*;
import static org.junit.jupiter.api.Assertions.*;

class LexerTest {

    private static List<TokenType> types(String sql) {
        return Lexer.tokenize(sql).stream().map(Token::type).toList();
    }

    private static Token single(String sql) {
        List<Token> tokens = Lexer.tokenize(sql);
        assertEquals(2, tokens.size(), () -> "expected one token plus EOF but got " + tokens);
        return tokens.get(0);
    }

    @Test
    void emptyInputIsJustEof() {
        assertEquals(List.of(EOF), types(""));
        assertEquals(List.of(EOF), types("   \n\t  "));
    }

    @Test
    void simpleSelect() {
        assertEquals(
                List.of(SELECT, IDENTIFIER, COMMA, IDENTIFIER, FROM, IDENTIFIER, WHERE, IDENTIFIER, GT_EQ, INTEGER, SEMICOLON, EOF),
                types("SELECT name, age FROM users WHERE age >= 18;"));
    }

    @Test
    void keywordsAreCaseInsensitive() {
        assertEquals(List.of(SELECT, DISTINCT, FROM, EOF), types("select DiStInCt FROM"));
    }

    @Test
    void keywordTokenKeepsOriginalText() {
        assertEquals("SeLeCt", single("SeLeCt").text());
    }

    @Test
    void identifiersAreFoldedToLowerCase() {
        Token t = single("UserName");
        assertEquals(IDENTIFIER, t.type());
        assertEquals("UserName", t.text());
        assertEquals("username", t.name());
    }

    @Test
    void identifiersMayContainDigitsUnderscoreAndDollar() {
        Token t = single("_order_2024$x");
        assertEquals(IDENTIFIER, t.type());
        assertEquals("_order_2024$x", t.name());
    }

    @Test
    void quotedIdentifierKeepsCaseAndAllowsKeywords() {
        Token t = single("\"Order\"");
        assertEquals(QUOTED_IDENTIFIER, t.type());
        assertEquals("Order", t.name());
    }

    @Test
    void quotedIdentifierWithEscapedQuoteAndSpaces() {
        assertEquals("first \"nick\" name", single("\"first \"\"nick\"\" name\"").name());
    }

    @Test
    void emptyQuotedIdentifierIsRejected() {
        SqlSyntaxException e = assertThrows(SqlSyntaxException.class, () -> Lexer.tokenize("SELECT \"\""));
        assertEquals("Empty quoted identifier", e.reason());
    }

    @Test
    void nameOnNonIdentifierThrows() {
        assertThrows(IllegalStateException.class, () -> single("SELECT").name());
    }

    @Test
    void stringLiteral() {
        Token t = single("'Mumbai'");
        assertEquals(STRING, t.type());
        assertEquals("Mumbai", t.value());
        assertEquals("'Mumbai'", t.text());
    }

    @Test
    void stringLiteralWithEscapedQuote() {
        assertEquals("it's", single("'it''s'").value());
        assertEquals("'", single("''''").value());
        assertEquals("", single("''").value());
    }

    @Test
    void stringLiteralMaySpanLines() {
        List<Token> tokens = Lexer.tokenize("'a\nb' x");
        assertEquals("a\nb", tokens.get(0).value());
        assertEquals(2, tokens.get(1).line());
        assertEquals(4, tokens.get(1).column());
    }

    @Test
    void commentMarkersInsideStringsAreText() {
        assertEquals("-- not a comment /* nor this */", single("'-- not a comment /* nor this */'").value());
    }

    @Test
    void integers() {
        Token t = single("42");
        assertEquals(INTEGER, t.type());
        assertEquals(42L, t.value());
        assertEquals(0L, single("0").value());
        assertEquals(Long.MAX_VALUE, single("9223372036854775807").value());
    }

    @Test
    void integerTooBigForLongBecomesDecimal() {
        Token t = single("9223372036854775808");
        assertEquals(DECIMAL, t.type());
        assertEquals(new BigDecimal("9223372036854775808"), t.value());
    }

    @ParameterizedTest
    @ValueSource(strings = {"3.14", ".5", "5.", "1e3", "1E3", "2.5e-4", "6.02E+23"})
    void decimals(String text) {
        Token t = single(text);
        assertEquals(DECIMAL, t.type());
        assertEquals(0, new BigDecimal(text).compareTo((BigDecimal) t.value()), () -> text + " -> " + t.value());
    }

    @Test
    void minusIsAlwaysSeparateToken() {
        assertEquals(List.of(MINUS, INTEGER, EOF), types("-5"));
        assertEquals(List.of(IDENTIFIER, MINUS, INTEGER, EOF), types("a-1"));
    }

    @Test
    void dotBetweenNamesIsQualifiedName() {
        assertEquals(List.of(IDENTIFIER, DOT, IDENTIFIER, EOF), types("u.name"));
        assertEquals(List.of(IDENTIFIER, DOT, STAR, EOF), types("u.*"));
    }

    @Test
    void malformedExponentIsRejected() {
        SqlSyntaxException e = assertThrows(SqlSyntaxException.class, () -> Lexer.tokenize("1e+"));
        assertEquals("Malformed exponent in number", e.reason());
    }

    @Test
    void letterRightAfterNumberIsRejected() {
        SqlSyntaxException e = assertThrows(SqlSyntaxException.class, () -> Lexer.tokenize("SELECT 12abc"));
        assertTrue(e.reason().contains("after number"), e.getMessage());
        assertEquals(10, e.column());
    }

    @Test
    void allOperators() {
        assertEquals(
                List.of(EQ, NOT_EQ, NOT_EQ, LT, LT_EQ, GT, GT_EQ, PLUS, MINUS, STAR, SLASH, PERCENT, CONCAT, EOF),
                types("= <> != < <= > >= + - * / % ||"));
    }

    @Test
    void operatorsWithoutSpaces() {
        assertEquals(List.of(IDENTIFIER, LT_EQ, INTEGER, AND, IDENTIFIER, NOT_EQ, STRING, EOF), types("a<=1 AND b<>'x'"));
    }

    @Test
    void punctuation() {
        assertEquals(List.of(LPAREN, RPAREN, COMMA, DOT, SEMICOLON, EOF), types("( ) , . ;"));
    }

    @Test
    void loneBangOrPipeIsRejected() {
        assertThrows(SqlSyntaxException.class, () -> Lexer.tokenize("a ! b"));
        SqlSyntaxException e = assertThrows(SqlSyntaxException.class, () -> Lexer.tokenize("a | b"));
        assertTrue(e.reason().contains("||"));
    }

    @Test
    void lineCommentsAreSkipped() {
        assertEquals(List.of(SELECT, INTEGER, EOF), types("SELECT -- the answer\n 42 -- trailing"));
    }

    @Test
    void blockCommentsAreSkipped() {
        assertEquals(List.of(SELECT, INTEGER, EOF), types("SELECT /* multi\nline */ 1 /**/"));
    }

    @Test
    void unterminatedBlockComment() {
        SqlSyntaxException e = assertThrows(SqlSyntaxException.class, () -> Lexer.tokenize("SELECT 1 /* oops"));
        assertEquals("Unterminated block comment", e.reason());
        assertEquals(10, e.column());
    }

    @Test
    void unterminatedStringPointsAtOpeningQuote() {
        SqlSyntaxException e = assertThrows(SqlSyntaxException.class,
                () -> Lexer.tokenize("SELECT name FROM users WHERE city = 'Pune"));
        assertEquals("Unterminated string literal", e.reason());
        assertEquals(1, e.line());
        assertEquals(37, e.column());
        assertEquals("""
                Unterminated string literal at line 1, column 37
                  SELECT name FROM users WHERE city = 'Pune
                                                      ^""", e.getMessage());
    }

    @Test
    void errorOnLaterLineShowsThatLine() {
        SqlSyntaxException e = assertThrows(SqlSyntaxException.class,
                () -> Lexer.tokenize("SELECT a\nFROM t\nWHERE a # 1"));
        assertEquals(3, e.line());
        assertEquals(9, e.column());
        assertTrue(e.getMessage().endsWith("  WHERE a # 1\n          ^"), e.getMessage());
    }

    @Test
    void unterminatedQuotedIdentifier() {
        SqlSyntaxException e = assertThrows(SqlSyntaxException.class, () -> Lexer.tokenize("SELECT \"abc"));
        assertEquals("Unterminated quoted identifier", e.reason());
    }

    @Test
    void controlCharactersAreShownEscaped() {
        SqlSyntaxException e = assertThrows(SqlSyntaxException.class, () -> Lexer.tokenize("SELECT \u0001"));
        assertTrue(e.reason().contains("\\u0001"), e.reason());
    }

    @Test
    void positionsAreTracked() {
        List<Token> tokens = Lexer.tokenize("SELECT a,\n  b\nFROM t");
        Token b = tokens.get(3);
        assertEquals("b", b.text());
        assertEquals(2, b.line());
        assertEquals(3, b.column());
        assertEquals(12, b.offset());
        Token from = tokens.get(4);
        assertEquals(3, from.line());
        assertEquals(1, from.column());
    }

    @Test
    void eofPositionIsEndOfInput() {
        List<Token> tokens = Lexer.tokenize("a\nbc");
        Token eof = tokens.get(tokens.size() - 1);
        assertEquals(EOF, eof.type());
        assertEquals(4, eof.offset());
        assertEquals(2, eof.line());
        assertEquals(3, eof.column());
    }

    @Test
    void nullInputIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> Lexer.tokenize(null));
    }

    @Test
    void unicodeLettersAreIdentifiers() {
        assertEquals("शहर", single("शहर").name());
    }

    @Test
    void realisticQuery() {
        String sql = """
                SELECT c.city, COUNT(*) AS orders, AVG(o.amount)
                FROM orders o
                JOIN customers c ON o.customer_id = c.id
                WHERE o.amount > 100.50 AND c.city IN ('Pune', 'Mumbai')
                GROUP BY c.city
                HAVING COUNT(*) >= 2
                ORDER BY orders DESC
                LIMIT 10;
                """;
        List<Token> tokens = Lexer.tokenize(sql);
        assertEquals(EOF, tokens.get(tokens.size() - 1).type());
        assertEquals(68, tokens.size());
        assertTrue(tokens.stream().noneMatch(t -> t.text().isBlank() && t.type() != EOF));
    }

    @Test
    void keywordClassification() {
        assertTrue(SELECT.isKeyword());
        assertTrue(WITH.isKeyword());
        assertFalse(IDENTIFIER.isKeyword());
        assertFalse(EQ.isKeyword());
        assertFalse(EOF.isKeyword());
    }
}
