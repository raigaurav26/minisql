# minisql

[![CI](https://github.com/raigaurav26/minisql/actions/workflows/ci.yml/badge.svg)](https://github.com/raigaurav26/minisql/actions/workflows/ci.yml)

A SQL query engine written from scratch in Java 21. It has no parser generator and no database library underneath, just the same pieces a real database uses: a tokenizer, a recursive-descent parser, a query planner with an optimizer, and an iterator-based executor that runs queries over CSV files.

The goal is to show how a SQL query goes from text to results:

```
SQL text ──► Lexer ──► Parser ──► AST ──► Planner ──► Optimizer ──► Executor ──► rows
           (tokens)                    (logical plan)  (rewrites)   (Volcano iterators)
```

## Status

Work in progress, built one step a day. See [docs/PLAN.md](docs/PLAN.md) for the full plan.

- [x] **Day 1: Tokenizer.** Hand-written single-pass lexer with keywords, quoted identifiers, string escapes, numbers with exponents, comments, and line/column tracking.
- [x] **Day 2: Parser and AST.** Recursive-descent parser for full `SELECT` statements (joins, `GROUP BY`, `HAVING`, `ORDER BY`, `LIMIT`/`OFFSET`), expression precedence, `CASE`, `IN`, `BETWEEN`, `LIKE`, `IS NULL`, and an AST that prints itself back to SQL.
- [ ] Day 3: Types and CSV tables
- [ ] Day 4: Executor (scan, filter, project)
- [ ] Day 5: `ORDER BY`, `LIMIT`, `DISTINCT`, `LIKE`, `IN`, `CASE`
- [ ] Day 6: `GROUP BY` and aggregates
- [ ] Day 7: Joins (nested-loop and hash)
- [ ] Day 8: Planner and `EXPLAIN`
- [ ] Day 9: Optimizer (predicate pushdown, constant folding, projection pruning)
- [ ] Day 10: Subqueries and `WITH`
- [ ] Day 11: `CREATE TABLE` and `INSERT`
- [ ] Day 12: Differential testing against H2
- [ ] Day 13: Interactive shell and benchmark
- [ ] Day 14: Architecture diagram and polish

## The tokenizer

`Lexer.tokenize(sql)` turns a SQL string into a list of tokens that always ends with `EOF`.

```java
List<Token> tokens = Lexer.tokenize("SELECT name FROM users WHERE age >= 18");
// SELECT, IDENTIFIER(name), FROM, IDENTIFIER(users), WHERE, IDENTIFIER(age), GT_EQ, INTEGER(18), EOF
```

What it handles:

| Input | Result |
|-------|--------|
| `select`, `SeLeCt` | keyword `SELECT` (keywords are case-insensitive) |
| `UserName` | identifier, name folded to `username` |
| `"Order"`, `"a""b"` | quoted identifier, case kept, `""` is an escaped quote |
| `'it''s'` | string `it's` |
| `42`, `3.14`, `.5`, `1e3` | `INTEGER` (as `long`) or `DECIMAL` (as `BigDecimal`) |
| `-- comment`, `/* comment */` | skipped |
| `<>` and `!=` | both `NOT_EQ` |

Errors point at the exact spot:

```
Unterminated string literal at line 1, column 37
  SELECT name FROM users WHERE city = 'Pune
                                      ^
```

## The parser

`Parser.parse(sql)` builds an AST from Java records (`Select`, `FromItem`, `Expr`). Every node prints itself back to SQL with `toSql()`, fully parenthesised, which makes precedence easy to check:

```java
Parser.parseExpression("a = 1 OR b = 2 AND NOT c").toSql();
// ((a = 1) OR ((b = 2) AND (NOT c)))

Parser.parse("SELECT city, COUNT(*) n FROM orders o JOIN customers c ON o.cid = c.id GROUP BY city");
```

Operator precedence, lowest first:

| Level | Operators |
|-------|-----------|
| 1 | `OR` |
| 2 | `AND` |
| 3 | `NOT` |
| 4 | `=` `<>` `<` `<=` `>` `>=` `IS [NOT] NULL` `[NOT] IN` `[NOT] BETWEEN` `[NOT] LIKE` |
| 5 | `\|\|` |
| 6 | `+` `-` |
| 7 | `*` `/` `%` |
| 8 | unary `-` `+` |

Design choices:

- Binary operators are left-associative: `1 - 2 - 3` is `(1 - 2) - 3`.
- Comparisons don't chain. `a = b = c` is an error with a hint to use `AND` or parentheses.
- Nesting deeper than 200 levels is rejected with a syntax error instead of a `StackOverflowError`.
- Joins are left-deep: `a JOIN b ... LEFT JOIN c ...` becomes `(a JOIN b) LEFT JOIN c`. `FROM a, b` is a `CROSS JOIN`.
- Parse errors say what was expected and what was found, with the line and column:

```
Expected ON and a join condition but found 'WHERE' at line 1, column 24
  SELECT * FROM a JOIN b WHERE x = 1
                         ^
```

Tests include 300 random expression trees that are printed and parsed again to check that printing and parsing agree.

## Build and test

Requires Java 21 and Maven.

```bash
mvn verify
```

## Project layout

```
src/main/java/com/minisql/
  lexer/    Token, TokenType, Lexer
  parser/   Parser (recursive descent)
  ast/      Select, FromItem, SelectItem, OrderItem, Expr and operators
  error/    SqlSyntaxException
```
