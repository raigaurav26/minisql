package com.minisql.parser;

import com.minisql.ast.BinaryOp;
import com.minisql.ast.ColumnDef;
import com.minisql.ast.CreateTable;
import com.minisql.ast.Insert;
import com.minisql.ast.Expr;
import com.minisql.ast.FromItem;
import com.minisql.ast.FromItem.JoinType;
import com.minisql.ast.OrderItem;
import com.minisql.ast.Select;
import com.minisql.ast.SelectItem;
import com.minisql.ast.Statement;
import com.minisql.ast.UnaryOp;
import com.minisql.error.SqlSyntaxException;
import com.minisql.lexer.Lexer;
import com.minisql.lexer.Token;
import com.minisql.lexer.TokenType;
import com.minisql.types.DataType;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static com.minisql.lexer.TokenType.*;

/**
 * Recursive-descent parser that turns tokens into an AST.
 *
 * <p>Expression precedence, lowest first:
 * <pre>
 *   OR
 *   AND
 *   NOT
 *   =  &lt;&gt;  &lt;  &lt;=  &gt;  &gt;=  IS [NOT] NULL  [NOT] IN  [NOT] BETWEEN  [NOT] LIKE
 *   ||
 *   +  -
 *   *  /  %
 *   unary -  +
 *   literals, columns, function calls, CASE, ( expr )
 * </pre>
 * Binary operators are left-associative. Comparisons do not chain: {@code a = b = c} is an error.
 */
public final class Parser {

    /** Expressions nested deeper than this are rejected instead of overflowing the stack. */
    static final int MAX_DEPTH = 200;

    private final String sql;
    private final List<Token> tokens;
    private int pos;
    private int depth;

    private Parser(String sql) {
        this.sql = sql;
        this.tokens = Lexer.tokenize(sql);
    }

    /** Parses exactly one statement, optionally followed by a semicolon. */
    public static Statement parse(String sql) {
        Parser p = new Parser(sql);
        Statement statement = p.statement();
        p.match(SEMICOLON);
        p.expect(EOF, "end of statement");
        return statement;
    }

    /** Parses a statement that must be a SELECT. */
    public static Select parseSelect(String sql) {
        if (parse(sql) instanceof Select select) {
            return select;
        }
        throw new IllegalArgumentException("Not a SELECT statement: " + sql);
    }

    /** Parses a standalone expression such as {@code price * 2 > 100}. */
    public static Expr parseExpression(String sql) {
        Parser p = new Parser(sql);
        Expr expr = p.expression();
        p.expect(EOF, "end of expression");
        return expr;
    }

    // ---------------------------------------------------------------- statements

    private Statement statement() {
        if (check(SELECT) || check(WITH)) {
            return query();
        }
        if (match(EXPLAIN)) {
            boolean analyze = false;
            if (check(IDENTIFIER) && peek().name().equals("analyze")) {
                advance();
                analyze = true;
            }
            if (!check(SELECT) && !check(WITH)) {
                throw errorAtCurrent("Expected SELECT after EXPLAIN" + (analyze ? " ANALYZE" : ""));
            }
            return new com.minisql.ast.Explain(query(), analyze);
        }
        if (match(CREATE)) {
            return createTable();
        }
        if (match(INSERT)) {
            return insert();
        }
        throw errorAtCurrent("Expected a statement (SELECT, EXPLAIN, CREATE TABLE or INSERT)");
    }

    /** After CREATE: {@code TABLE [IF NOT EXISTS] name (column type, ...)}. */
    private Statement createTable() {
        expect(TABLE, "TABLE after CREATE");
        boolean ifNotExists = false;
        if (check(IDENTIFIER) && peek().name().equals("if")) {
            advance();
            expect(NOT, "NOT after IF");
            expect(EXISTS, "EXISTS after IF NOT");
            ifNotExists = true;
        }
        String table = name("a table name");
        expect(LPAREN, "( before the column list");
        List<ColumnDef> columns = new ArrayList<>();
        do {
            Token nameToken = peek();
            String column = name("a column name");
            for (ColumnDef c : columns) {
                if (c.name().equals(column)) {
                    throw error("Column '" + column + "' is listed more than once", nameToken);
                }
            }
            columns.add(new ColumnDef(column, columnType()));
        } while (match(COMMA));
        expect(RPAREN, ") after the column list");
        return new CreateTable(table, columns, ifNotExists);
    }

    /** A type name such as {@code int} or {@code varchar(40)}; a length in parentheses is accepted and ignored. */
    private DataType columnType() {
        Token typeToken = peek();
        if (!check(IDENTIFIER)) {
            throw errorAtCurrent("Expected a column type (int, double, text or bool)");
        }
        DataType type;
        try {
            type = DataType.fromName(advance().name());
        } catch (IllegalArgumentException e) {
            throw error(e.getMessage(), typeToken);
        }
        if (match(LPAREN)) {
            expect(INTEGER, "a length");
            if (match(COMMA)) {
                expect(INTEGER, "a scale");
            }
            expect(RPAREN, ") after the length");
        }
        return type;
    }

    /** After INSERT: {@code INTO table [(column, ...)] VALUES (...), ...} or {@code ... SELECT ...}. */
    private Statement insert() {
        expect(INTO, "INTO after INSERT");
        String table = name("a table name");
        List<String> columns = new ArrayList<>();
        if (match(LPAREN)) {
            do {
                Token nameToken = peek();
                String column = name("a column name");
                if (columns.contains(column)) {
                    throw error("Column '" + column + "' is listed more than once", nameToken);
                }
                columns.add(column);
            } while (match(COMMA));
            expect(RPAREN, ") after the column list");
        }
        if (check(SELECT) || check(WITH)) {
            return new Insert(table, columns, List.of(), query());
        }
        expect(VALUES, "VALUES or SELECT");
        List<List<Expr>> rows = new ArrayList<>();
        do {
            Token start = expect(LPAREN, "( before the values");
            List<Expr> row = new ArrayList<>();
            do {
                row.add(expression());
            } while (match(COMMA));
            expect(RPAREN, ") after the values");
            if (!rows.isEmpty() && row.size() != rows.get(0).size()) {
                throw error("Every row of VALUES must have the same number of values: the first has "
                        + rows.get(0).size() + ", this one has " + row.size(), start);
            }
            rows.add(row);
        } while (match(COMMA));
        return new Insert(table, columns, rows, null);
    }

    /** {@code [WITH name AS (query), ...] SELECT ...} */
    private Select query() {
        if (!match(WITH)) {
            return select();
        }
        List<com.minisql.ast.Cte> ctes = new ArrayList<>();
        do {
            Token nameToken = peek();
            String name = name("a name for the WITH query");
            for (com.minisql.ast.Cte c : ctes) {
                if (c.name().equals(name)) {
                    throw error("WITH query name '" + name + "' is used more than once", nameToken);
                }
            }
            expect(AS, "AS after the WITH query name");
            expect(LPAREN, "( before the WITH query");
            Select q = query();
            expect(RPAREN, ") after the WITH query");
            ctes.add(new com.minisql.ast.Cte(name, q));
        } while (match(COMMA));
        if (!check(SELECT)) {
            throw errorAtCurrent("Expected SELECT after the WITH clause");
        }
        return select().withCtes(ctes);
    }

    private Select select() {
        expect(SELECT, "SELECT");
        boolean distinct = match(DISTINCT);
        List<SelectItem> items = new ArrayList<>();
        do {
            items.add(selectItem());
        } while (match(COMMA));

        FromItem from = null;
        if (match(FROM)) {
            from = fromClause();
        }
        Expr where = match(WHERE) ? expression() : null;

        List<Expr> groupBy = new ArrayList<>();
        if (match(GROUP)) {
            expect(BY, "BY after GROUP");
            do {
                groupBy.add(expression());
            } while (match(COMMA));
        }
        Expr having = match(HAVING) ? expression() : null;

        List<OrderItem> orderBy = new ArrayList<>();
        if (match(ORDER)) {
            expect(BY, "BY after ORDER");
            do {
                Expr key = expression();
                boolean desc = false;
                if (match(DESC)) {
                    desc = true;
                } else {
                    match(ASC);
                }
                orderBy.add(new OrderItem(key, desc));
            } while (match(COMMA));
        }

        Expr limit = null;
        Expr offset = null;
        if (match(LIMIT)) {
            limit = expression();
        }
        if (match(OFFSET)) {
            offset = expression();
        }

        Token start = tokens.get(0);
        if (from == null && items.stream().anyMatch(i -> i.expr() instanceof Expr.Star)) {
            throw error("SELECT * needs a FROM clause", start);
        }
        return new Select(distinct, items, from, where, groupBy, having, orderBy, limit, offset);
    }

    private SelectItem selectItem() {
        if (check(STAR)) {
            advance();
            return new SelectItem(new Expr.Star(null), null);
        }
        if (isName(peek()) && peek(1).is(DOT) && peek(2).is(STAR)) {
            String table = advance().name();
            advance(); // .
            advance(); // *
            return new SelectItem(new Expr.Star(table), null);
        }
        Expr expr = expression();
        return new SelectItem(expr, optionalAlias());
    }

    /** {@code AS name}, a bare name, or nothing. */
    private String optionalAlias() {
        if (match(AS)) {
            return name("alias after AS");
        }
        if (isName(peek())) {
            return advance().name();
        }
        return null;
    }

    private FromItem fromClause() {
        FromItem left = tableRef();
        while (true) {
            if (match(COMMA)) {
                left = new FromItem.Join(left, tableRef(), JoinType.CROSS, null);
            } else if (match(CROSS)) {
                expect(JOIN, "JOIN after CROSS");
                left = new FromItem.Join(left, tableRef(), JoinType.CROSS, null);
            } else if (check(JOIN) || check(INNER) || check(LEFT)) {
                JoinType type = JoinType.INNER;
                if (match(LEFT)) {
                    match(OUTER);
                    type = JoinType.LEFT;
                } else {
                    match(INNER);
                }
                expect(JOIN, "JOIN");
                FromItem right = tableRef();
                expect(ON, "ON and a join condition");
                left = new FromItem.Join(left, right, type, expression());
            } else {
                return left;
            }
        }
    }

    private FromItem.TableRef tableRef() {
        String name = name("table name");
        return new FromItem.TableRef(name, optionalAlias());
    }

    // ---------------------------------------------------------------- expressions

    private Expr expression() {
        if (++depth > MAX_DEPTH) {
            throw errorAtCurrent("Expression is nested too deeply");
        }
        try {
            return or();
        } finally {
            depth--;
        }
    }

    private Expr or() {
        Expr left = and();
        while (match(OR)) {
            left = new Expr.Binary(BinaryOp.OR, left, and());
        }
        return left;
    }

    private Expr and() {
        Expr left = not();
        while (match(AND)) {
            left = new Expr.Binary(BinaryOp.AND, left, not());
        }
        return left;
    }

    private Expr not() {
        if (match(NOT)) {
            if (++depth > MAX_DEPTH) {
                throw errorAtCurrent("Expression is nested too deeply");
            }
            try {
                return new Expr.Unary(UnaryOp.NOT, not());
            } finally {
                depth--;
            }
        }
        return comparison();
    }

    private Expr comparison() {
        Expr left = concat();
        Token opToken = peek();
        BinaryOp op = comparisonOp(opToken.type());
        Expr result;
        if (op != null) {
            advance();
            result = new Expr.Binary(op, left, concat());
        } else if (check(IS)) {
            advance();
            boolean negated = match(NOT);
            expect(NULL, "NULL after IS" + (negated ? " NOT" : ""));
            result = new Expr.IsNull(left, negated);
        } else {
            boolean negated = false;
            if (check(NOT) && (peek(1).is(IN) || peek(1).is(BETWEEN) || peek(1).is(LIKE))) {
                advance();
                negated = true;
            }
            if (match(IN)) {
                result = inList(left, negated);
            } else if (match(BETWEEN)) {
                Expr low = concat();
                expect(AND, "AND in BETWEEN");
                result = new Expr.Between(left, low, concat(), negated);
            } else if (match(LIKE)) {
                result = new Expr.Like(left, concat(), negated);
            } else {
                return left;
            }
        }
        if (comparisonOp(peek().type()) != null || check(IS) || check(IN) || check(BETWEEN) || check(LIKE)) {
            throw errorAtCurrent("Comparisons cannot be chained; use AND or parentheses");
        }
        return result;
    }

    private Expr inList(Expr left, boolean negated) {
        expect(LPAREN, "( after IN");
        if (check(SELECT) || check(WITH)) {
            Select q = query();
            expect(RPAREN, ") to close the subquery");
            return new Expr.InSubquery(left, q, negated);
        }
        List<Expr> values = new ArrayList<>();
        do {
            values.add(expression());
        } while (match(COMMA));
        expect(RPAREN, ") to close the IN list");
        return new Expr.InList(left, values, negated);
    }

    private static BinaryOp comparisonOp(TokenType type) {
        return switch (type) {
            case EQ -> BinaryOp.EQ;
            case NOT_EQ -> BinaryOp.NOT_EQ;
            case LT -> BinaryOp.LT;
            case LT_EQ -> BinaryOp.LT_EQ;
            case GT -> BinaryOp.GT;
            case GT_EQ -> BinaryOp.GT_EQ;
            default -> null;
        };
    }

    private Expr concat() {
        Expr left = additive();
        while (match(CONCAT)) {
            left = new Expr.Binary(BinaryOp.CONCAT, left, additive());
        }
        return left;
    }

    private Expr additive() {
        Expr left = multiplicative();
        while (true) {
            if (match(PLUS)) {
                left = new Expr.Binary(BinaryOp.ADD, left, multiplicative());
            } else if (match(MINUS)) {
                left = new Expr.Binary(BinaryOp.SUBTRACT, left, multiplicative());
            } else {
                return left;
            }
        }
    }

    private Expr multiplicative() {
        Expr left = unary();
        while (true) {
            BinaryOp op = switch (peek().type()) {
                case STAR -> BinaryOp.MULTIPLY;
                case SLASH -> BinaryOp.DIVIDE;
                case PERCENT -> BinaryOp.MODULO;
                default -> null;
            };
            if (op == null) {
                return left;
            }
            advance();
            left = new Expr.Binary(op, left, unary());
        }
    }

    private Expr unary() {
        if (check(MINUS) || check(PLUS)) {
            UnaryOp op = advance().is(MINUS) ? UnaryOp.NEGATE : UnaryOp.PLUS;
            if (++depth > MAX_DEPTH) {
                throw errorAtCurrent("Expression is nested too deeply");
            }
            try {
                return new Expr.Unary(op, unary());
            } finally {
                depth--;
            }
        }
        return primary();
    }

    private Expr primary() {
        Token t = peek();
        switch (t.type()) {
            case INTEGER, DECIMAL, STRING -> {
                advance();
                return new Expr.Literal(t.value());
            }
            case NULL -> {
                advance();
                return Expr.Literal.NULL;
            }
            case TRUE, FALSE -> {
                advance();
                return new Expr.Literal(t.is(TRUE));
            }
            case LPAREN -> {
                advance();
                if (check(SELECT) || check(WITH)) {
                    Select q = query();
                    expect(RPAREN, ") to close the subquery");
                    return new Expr.ScalarSubquery(q);
                }
                Expr inner = expression();
                expect(RPAREN, ")");
                return inner;
            }
            case CASE -> {
                return caseExpr();
            }
            case EXISTS -> {
                advance();
                expect(LPAREN, "( after EXISTS");
                if (!check(SELECT) && !check(WITH)) {
                    throw errorAtCurrent("Expected SELECT after EXISTS (");
                }
                Select q = query();
                expect(RPAREN, ") to close the subquery");
                return new Expr.Exists(q);
            }
            case IDENTIFIER, QUOTED_IDENTIFIER -> {
                return nameExpr();
            }
            case STAR -> throw errorAtCurrent("* is only allowed in the select list or in COUNT(*)");
            default -> throw errorAtCurrent("Expected an expression");
        }
    }

    /** A column, a qualified column or a function call. */
    private Expr nameExpr() {
        Token first = advance();
        if (first.is(IDENTIFIER) && check(LPAREN)) {
            return functionCall(first.name());
        }
        if (match(DOT)) {
            if (check(STAR)) {
                throw errorAtCurrent(first.name() + ".* is only allowed in the select list");
            }
            return new Expr.ColumnRef(first.name(), name("column name after '.'"));
        }
        return new Expr.ColumnRef(first.name());
    }

    private Expr functionCall(String name) {
        expect(LPAREN, "(");
        if (match(RPAREN)) {
            return new Expr.FunctionCall(name, List.of(), false);
        }
        if (check(STAR)) {
            Token star = advance();
            if (!name.equals("count")) {
                throw error("* is only allowed in COUNT(*), not " + name.toUpperCase(Locale.ROOT) + "(*)", star);
            }
            expect(RPAREN, ") after COUNT(*");
            return new Expr.FunctionCall(name, List.of(new Expr.Star(null)), false);
        }
        boolean distinct = match(DISTINCT);
        List<Expr> args = new ArrayList<>();
        do {
            args.add(expression());
        } while (match(COMMA));
        expect(RPAREN, ") to close " + name.toUpperCase(Locale.ROOT) + "(");
        return new Expr.FunctionCall(name, args, distinct);
    }

    private Expr caseExpr() {
        expect(CASE, "CASE");
        Expr operand = check(WHEN) || check(ELSE) || check(END) ? null : expression();
        List<Expr.When> whens = new ArrayList<>();
        if (!check(WHEN)) {
            throw errorAtCurrent("Expected WHEN in CASE");
        }
        while (match(WHEN)) {
            Expr condition = expression();
            expect(THEN, "THEN");
            whens.add(new Expr.When(condition, expression()));
        }
        Expr elseResult = match(ELSE) ? expression() : null;
        expect(END, "END to close CASE");
        return new Expr.Case(operand, whens, elseResult);
    }

    // ---------------------------------------------------------------- token helpers

    private String name(String what) {
        if (!isName(peek())) {
            throw errorAtCurrent("Expected " + what);
        }
        return advance().name();
    }

    private static boolean isName(Token t) {
        return t.is(IDENTIFIER) || t.is(QUOTED_IDENTIFIER);
    }

    private Token peek() {
        return tokens.get(pos);
    }

    private Token peek(int ahead) {
        return tokens.get(Math.min(pos + ahead, tokens.size() - 1));
    }

    private boolean check(TokenType type) {
        return peek().is(type);
    }

    private Token advance() {
        Token t = peek();
        if (!t.is(EOF)) {
            pos++;
        }
        return t;
    }

    private boolean match(TokenType type) {
        if (check(type)) {
            advance();
            return true;
        }
        return false;
    }

    private Token expect(TokenType type, String what) {
        if (!check(type)) {
            throw errorAtCurrent("Expected " + what);
        }
        return advance();
    }

    private SqlSyntaxException errorAtCurrent(String reason) {
        Token t = peek();
        String found = t.is(EOF) ? "end of input" : "'" + t.text() + "'";
        return error(reason + " but found " + found, t);
    }

    private SqlSyntaxException error(String reason, Token at) {
        return new SqlSyntaxException(reason, sql, at.offset(), at.line(), at.column());
    }
}
