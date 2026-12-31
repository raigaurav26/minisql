# minisql

[![CI](https://github.com/raigaurav26/minisql/actions/workflows/ci.yml/badge.svg)](https://github.com/raigaurav26/minisql/actions/workflows/ci.yml)

A SQL query engine written from scratch in Java 21. It has no parser generator and no database library underneath, just the same pieces a real database uses: a tokenizer, a recursive-descent parser, a rule-based optimizer, a query planner and an iterator-based executor that runs queries over CSV files.

- About 6,800 lines of engine code with **no runtime dependencies**, and about 4,200 lines of tests.
- **1,340 test runs** on every push: unit tests, 300 parser round-trips, 300 optimizer-on vs optimizer-off comparisons, and **1,200 random queries checked against the H2 database**.
- Syntax errors point at the exact spot: `Expected an expression but found end of input at line 1, column 11`, with the line and a caret.

## Quick start

Requires Java 21 and Maven.

```bash
mvn package
java -jar target/minisql.jar data
```

```
minisql> SELECT c.city, COUNT(*) AS orders, SUM(o.amount) AS total
      ->   FROM orders o JOIN customers c ON o.customer_id = c.id
      ->  GROUP BY c.city ORDER BY total DESC LIMIT 3;
+-----------+--------+---------+
| city      | orders | total   |
+-----------+--------+---------+
| Bengaluru |      2 | 31989.0 |
| Mumbai    |      3 | 10447.0 |
| Pune      |      2 |  3897.5 |
+-----------+--------+---------+
3 rows
```

Or from Java:

```java
QueryEngine engine = new QueryEngine(new CsvCatalog(Path.of("data")));
QueryResult result = engine.execute("SELECT name FROM customers WHERE age > 30 ORDER BY name");
System.out.print(result.format());
```

## What it supports

| Area | Supported |
|---|---|
| Queries | `SELECT [DISTINCT]`, `WHERE`, `GROUP BY` + `HAVING`, `ORDER BY` (names, aliases, positions, expressions), `LIMIT` / `OFFSET` |
| Joins | `INNER`, `LEFT`, `CROSS`, `FROM a, b`; hash join for equality conditions, nested-loop join for the rest |
| Expressions | arithmetic, comparisons, `AND` / `OR` / `NOT` with three-valued `NULL` logic, `LIKE`, `IN`, `BETWEEN`, `IS [NOT] NULL`, `CASE`, `\|\|` |
| Functions | `COUNT`, `SUM`, `AVG`, `MIN`, `MAX` (also `DISTINCT`), `UPPER`, `LOWER`, `LENGTH`, `TRIM`, `SUBSTR`, `REPLACE`, `ABS`, `ROUND`, `COALESCE`, `NULLIF` |
| Subqueries | `IN (SELECT ...)`, `EXISTS`, scalar subqueries, `WITH` queries |
| Writes | `CREATE TABLE`, `INSERT ... VALUES`, `INSERT ... SELECT`, crash-safe file rewrite |
| Tools | `EXPLAIN`, `EXPLAIN ANALYZE`, interactive shell, benchmark |
| Types | `INT` (64-bit, overflow is an error), `DOUBLE`, `TEXT`, `BOOL`, inferred from CSV data or declared in the header |

## Architecture

```mermaid
flowchart LR
    SQL["SQL text"] --> Lexer --> Parser --> AST
    AST --> Check["Plan as written<br/>(type checks, errors)"]
    AST --> Optimizer["Optimizer<br/>(rewrites the AST)"]
    Optimizer --> Planner["Planner<br/>(QueryEngine.build)"]
    Planner --> Ops["Operator tree"]
    Ops --> Exec["Executor<br/>(Volcano: open / next / close)"]
    Exec --> Result["QueryResult"]
    Catalog[("CsvCatalog<br/>folder of .csv files")] -. "schemas" .-> Check
    Catalog -. "schemas" .-> Optimizer
    Catalog -. "rows" .-> Exec
    AST -- "CREATE TABLE / INSERT" --> Writes["Type-checked rows"] --> Catalog
```

Life of a query, using the one from the quick start:

1. **Lexer** (`lexer`): the text becomes tokens such as `SELECT`, `IDENTIFIER(c)`, `DOT`, `IDENTIFIER(city)`, each with its line and column for error messages.
2. **Parser** (`parser`): a recursive-descent parser builds an immutable AST (`ast`) of records: a `Select` with a `Join` in `FROM`, `GROUP BY c.city`, and so on. Every node can print itself back to SQL, which the round-trip tests use.
3. **Plan as written**: the planner first builds the plan for the query exactly as written. This is where unknown columns, type errors such as `name + 1`, and ungrouped columns are reported, so the optimizer can never change or hide an error.
4. **Optimizer** (`optimizer`): rules rewrite the AST. They fold constants, push each filter down to the table it reads, turn `WHERE a.x = b.y` into a join key, move `HAVING` conditions that need no aggregate into `WHERE`, and note which columns each table scan needs.
5. **Planner** (`exec/QueryEngine`): turns the optimized AST into operators and compiles every expression once against its input's columns, so names become row positions and types are known before any row is read.
6. **Executor** (`exec`): operators pull rows from their children one at a time (the Volcano model). `HashJoin` builds a hash table on one side, `HashAggregate` groups rows, and `Sort` with `LIMIT` keeps only the best rows in a heap.

The plan for that query, from `EXPLAIN`:

```
Limit(3)
└─ Sort(total DESC; top 3)
   └─ Project(city, orders, total)
      └─ HashAggregate(group by c.city; COUNT(*), SUM(o.amount))
         └─ HashJoin(INNER, o.customer_id = c.id)
            ├─ TableScan(orders AS o; columns: customer_id, amount)
            └─ TableScan(customers AS c; columns: id, city)
```

| Package | What it does |
|---|---|
| `lexer` | Single-pass tokenizer with keywords, quoted names, escapes, comments and positions |
| `parser`, `ast` | Recursive-descent parser and the immutable syntax tree |
| `types`, `csv`, `catalog` | Values and comparisons, RFC 4180 CSV reading and writing, tables as CSV files |
| `optimizer` | Rule-based rewrites: folding, pushdown, join discovery, pruning |
| `exec` | Expression compiler, planner and operators (scan, filter, project, joins, aggregate, sort, limit, distinct, subqueries) |
| `shell`, `bench` | The interactive shell (the jar's entry point) and the benchmark |

## How it is tested

- **Unit tests** for every stage, with exact error messages checked.
- **Round trips**: 300 random expression trees are printed to SQL and parsed again, and must come back unchanged.
- **Optimizer differential**: 300 random queries must give the same rows with the optimizer on and off.
- **Join differential**: random joins must give the same rows with the hash join and the nested-loop join.
- **Differential testing against H2**: 1,200 random queries over random tables must give the same answers as a real database (see [below](#checking-answers-against-a-real-database)).
- **Bug planting**: each randomized test was checked by planting known bugs (`NOT IN` ignoring `NULL`s, wrong `LEFT JOIN` padding, an unstable top-N heap) and confirming that the test fails.

## Limitations

These are left out on purpose, to keep the engine small:

- Correlated subqueries (they are rejected with an error that names the outer column), `UPDATE`, `DELETE`, `UNION`, window functions and `NULLS FIRST`.
- Tables are loaded fully into memory and cached; there are no indexes, and a query runs on one thread.
- `INSERT` rewrites the whole CSV file, which is safe but is O(table size) per statement.
- Optimizer decisions are rule-based, with no statistics or cost model.

## How it was built

One step a day over 14 days, each ending with a green build. See [docs/PLAN.md](docs/PLAN.md) for the original plan.

- **Day 1: Tokenizer.** Hand-written single-pass lexer with keywords, quoted identifiers, string escapes, numbers with exponents, comments, and line/column tracking.
- **Day 2: Parser and AST.** Recursive-descent parser for full `SELECT` statements (joins, `GROUP BY`, `HAVING`, `ORDER BY`, `LIMIT`/`OFFSET`), expression precedence, `CASE`, `IN`, `BETWEEN`, `LIKE`, `IS NULL`, and an AST that prints itself back to SQL.
- **Day 3: Types and CSV tables.** RFC 4180 CSV reader, per-column type inference (`INT`, `DOUBLE`, `BOOL`, `TEXT`), optional typed headers, and a catalog that maps a folder of CSV files to tables.
- **Day 4: Executor.** Expression compiler with up-front type checking and SQL three-valued `NULL` logic, Volcano-style operators (scan, filter, project), scalar functions, and a `QueryEngine` that runs `SELECT ... FROM ... WHERE` over CSV tables.
- **Day 5: Sorting and richer filters.** `ORDER BY` (stable, multi-key, by name, alias, position or expression), `LIMIT`/`OFFSET`, `DISTINCT`, `LIKE`, `IN`, `BETWEEN` and `CASE`.
- **Day 6: `GROUP BY` and aggregates.** Hash aggregation with `COUNT`, `SUM`, `AVG`, `MIN`, `MAX` (including `DISTINCT`), `HAVING`, grouping by expressions or positions, and clear errors for ungrouped columns.
- **Day 7: Joins.** `INNER`, `LEFT` and `CROSS` joins (and `FROM a, b`), with a hash join for equality conditions and a nested-loop join for everything else.
- **Day 8: `EXPLAIN` and `EXPLAIN ANALYZE`.** Prints the operator tree with each operator's conditions, keys and columns; `ANALYZE` runs the query and adds row counts and timings per operator.
- **Day 9: Optimizer.** Constant folding, predicate pushdown (below joins, into join keys, `HAVING` into `WHERE`) and projection pruning, checked by a randomized test that compares every result with the unoptimized engine.
- **Day 10: Subqueries and `WITH`.** `IN (SELECT ...)`, `EXISTS`, scalar subqueries used as values, and `WITH` queries (chained, reusable, visible inside subqueries). Correlated subqueries are rejected with a clear error.
- **Day 11: `CREATE TABLE` and `INSERT`.** New tables are CSV files with typed headers. `INSERT ... VALUES` and `INSERT ... SELECT` check every value's type, then rewrite the file through a temporary file and an atomic rename, so a table is never left half written.
- **Day 12: Differential testing against H2.** 1,200 random queries over random tables run on minisql and on the H2 database, and every answer must match. It found a real bug on its first run (`ROUND` with negative digits).
- **Day 13: Interactive shell and benchmark.** A runnable jar with a SQL shell (multi-line statements, `.tables`, `.schema`, `.timer`), and a benchmark on 200,000 generated orders that led to two speed-ups: a faster number comparison and a top-N heap for `ORDER BY ... LIMIT` (1.36 s down to 8 ms).
- **Day 14: Architecture diagram and polish.** This README's quick start, feature table, architecture diagram, testing summary and limitations, plus a final cleanup.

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

## Tables are CSV files

Point the engine at a folder and every `.csv` file in it is a table: `data/customers.csv` is the table `customers`. The repo ships a small sample in [`data/`](data).

```csv
id,name,city,pincode,age,premium
1,Aarav Shah,Mumbai,400001,29,true
6,"Sharma, Ananya",Mumbai,400050,37,true
5,Rohan Das,Kolkata,700001,,false
```

```java
Catalog catalog = new CsvCatalog(Path.of("data"));
Table customers = catalog.table("customers");
customers.schema();  // (id INT, name TEXT, city TEXT, pincode INT, age INT, premium BOOL)
```

How column types are chosen:

- Each column gets the narrowest type that fits every value: `INT`, then `DOUBLE`, then `BOOL`, else `TEXT`.
- An empty cell is `NULL` and does not affect the type. A quoted empty cell `""` is an empty string.
- Numbers with leading zeros such as `007` keep the column `TEXT`, so PIN codes and phone numbers don't lose their zeros.
- A header can set the type itself, for example `pincode:text` or `amount:double`. Values that don't fit are reported with the file, line and column.

The CSV reader follows RFC 4180: quoted fields can hold commas, line breaks and `""` quotes, and it accepts `\n`, `\r\n` and `\r` line endings and a UTF-8 byte order mark. Loaded tables are cached and reloaded when the file changes. Table names are matched against the folder listing rather than turned into a path, so a name like `../secret` cannot read files outside the folder.

## Creating tables and inserting rows

```sql
CREATE TABLE notes (id int, body text, score double, done bool);
INSERT INTO notes VALUES (1, 'hi, there', 2, TRUE), (2, NULL, NULL, FALSE);
INSERT INTO notes (id, body) SELECT id, name FROM customers WHERE premium;
```

- `CREATE TABLE` makes `notes.csv` with a typed header, `id:int,body:text,score:double,done:bool`. Type names such as `integer`, `varchar(40)` and `decimal(10, 2)` are accepted. `IF NOT EXISTS` skips a table that is already there. Table names must be plain names (letters, digits and `_`) because they become file names.
- `INSERT` takes `VALUES` rows or a `SELECT`, with an optional column list. Columns that are left out get `NULL`. Values can be any expression, including subqueries.
- Every value is type checked against its column before anything is written: `NULL` fits any column, an `int` fits a `double` column, and anything else must match exactly (`Column 'id' is INT, but the value 'x' is TEXT`).
- **All or nothing.** The engine computes every new row first, so an error in any row (a type mismatch, `1 / 0`) leaves the table untouched. `INSERT INTO t SELECT * FROM t` reads only the rows that were there before.
- **Crash safe.** The whole table, old rows plus new, is written to a temporary file in the same folder and then renamed over the old file in one atomic step. A crash part way leaves either the old file or the new one, never half of one.
- The rewritten file gets a typed header, so a column's type cannot drift later (a `text` column holding only digits stays `text`).
- Limits, by design of the CSV format: a line break inside a value is stored as `\n`, and a one-column table cannot store `NULL` because that row would be an empty line, which CSV readers skip. This is reported as an error instead of losing the row.

## Running queries

```java
QueryEngine engine = new QueryEngine(new CsvCatalog(Path.of("data")));
System.out.print(engine.execute(
        "SELECT name, age FROM customers WHERE city = 'Pune'").format());
```

```
+---------------+-----+
| name          | age |
+---------------+-----+
| Diya Patel    |  34 |
| Neha Kulkarni |  31 |
+---------------+-----+
2 rows
```

How a query runs:

1. **Plan.** The engine builds a chain of operators: `TableScan (+ HashJoin / NestedLoopJoin) → Filter (WHERE) → HashAggregate (GROUP BY) → Filter (HAVING) → Project (select list) → Distinct → Sort (ORDER BY) → Limit`.
2. **Compile expressions.** Each expression is compiled once against the columns of its input. Column names become row positions and types are checked, so `SELECT name + 1 FROM customers` fails before any row is read, even if no row would match.
3. **Pull rows.** Operators follow the Volcano model: each `next()` call asks the child for one row, so rows stream through the plan without intermediate copies.

`NULL` follows SQL rules:

- Arithmetic, comparisons and `||` with `NULL` give `NULL`. `NULL = NULL` is `NULL`, not `TRUE`; use `IS NULL`.
- `AND`, `OR` and `NOT` use three-valued logic: `FALSE AND NULL` is `FALSE`, `TRUE OR NULL` is `TRUE`, `TRUE AND NULL` is `NULL`.
- `WHERE` keeps a row only when the condition is `TRUE`. A customer with no age appears in neither `age > 30` nor `NOT age > 30`.

### Seeing the plan: `EXPLAIN`

`EXPLAIN` shows how the engine will run a query, without running it:

```sql
EXPLAIN SELECT c.city, SUM(o.amount) AS total
FROM orders o JOIN customers c ON o.customer_id = c.id
WHERE o.quantity >= 1
GROUP BY c.city HAVING COUNT(*) > 1
ORDER BY total DESC LIMIT 3
```

```
Limit(3)
└─ Sort(total DESC; top 3)
   └─ Project(city, total)
      └─ Filter(COUNT(*) > 1)
         └─ HashAggregate(group by c.city; SUM(o.amount), COUNT(*))
            └─ HashJoin(INNER, o.customer_id = c.id)
               ├─ Filter(o.quantity >= 1)
               │  └─ TableScan(orders AS o; columns: customer_id, quantity, amount)
               └─ TableScan(customers AS c; columns: id, city)
```

`EXPLAIN ANALYZE` runs the query and adds how many rows each operator returned and the time spent in it (including its inputs):

```
Project(name)  [rows=2, time=0.119 ms]
└─ Limit(2 OFFSET 1)  [rows=2, time=0.115 ms]
   └─ Sort(pincode; top 3)  [rows=3, time=0.111 ms]
      └─ Project(name, pincode)  [rows=5, time=0.033 ms]
         └─ Filter(age > 30)  [rows=5, time=0.025 ms]
            └─ TableScan(customers; columns: name, pincode, age)  [rows=8, time=0.009 ms]
```

Here `Sort` kept only the best 3 of its 5 input rows (`top 3`, because `LIMIT 2 OFFSET 1` needs only 3), and `Limit` skipped 1 and returned 2. `ANALYZE` works by wrapping every operator in a counting decorator while the plan is built, so the operators themselves stay free of instrumentation code.

### The optimizer

Before a query is planned, a rule-based optimizer rewrites it. In the plan above it moved the `o.quantity >= 1` filter below the join (it only needs `orders`) and cut each scan down to the columns the query uses.

| Rule | Example |
|------|---------|
| Constant folding | `amount > 10 * 100` becomes `amount > 1000`; `WHERE 1 = 1 AND x` becomes `WHERE x`; a condition that is always `FALSE` or `NULL` becomes `FALSE` |
| Predicate pushdown | Each part of `WHERE` moves to the lowest point in the join tree that has the columns it needs |
| Join condition discovery | `FROM orders o, customers c WHERE o.customer_id = c.id` turns from a cross join plus a filter into a hash join |
| `HAVING` to `WHERE` | `GROUP BY city HAVING city <> 'Pune'` filters rows before grouping instead of groups after |
| Projection pruning | Each table scan returns only the columns the query reads |

Getting `LEFT JOIN` right is the subtle part. A `WHERE` condition on the left (preserved) side can move into it, but one on the right side cannot: `WHERE c.premium IS NULL` must see the `NULL`s that the join adds for unmatched rows, so it stays above the join. In the other direction, an `ON` condition that only touches the right side can be applied to the right input before joining.

Two safety nets keep the optimizer honest:

- The query is planned once exactly as written before it is optimized. Any error (unknown column, type mismatch) comes from that first pass, so the optimizer can never hide an error or report a different one. Constant expressions that fail, such as `1 / 0`, are not folded, so they still only fail if a row actually reaches them.
- A randomized test builds 300 queries from joins (inner, left, comma, three-way), mixed conditions and grouping, runs each with and without the optimizer, and requires exactly the same rows in the same order. Breaking the `LEFT JOIN` rule on purpose makes 26 of them fail.

### Sorting, limits and filters

```sql
SELECT DISTINCT city, premium
FROM customers
WHERE city LIKE '%e%' AND premium IS NOT NULL
ORDER BY city DESC, premium
LIMIT 3
```

- `ORDER BY` is a stable sort with any number of keys. A key can be an output alias, a position (`ORDER BY 2`), a select-list expression, or a column that is not selected at all; that column is carried as a hidden column and dropped after sorting. `NULL`s sort last in both directions.
- `LIMIT` and `OFFSET` take constant integers. The `Limit` operator stops pulling rows as soon as it has enough, so `LIMIT 1` over a large table reads only what it needs.
- `DISTINCT` keeps the first copy of each row and treats two `NULL`s as equal. With `DISTINCT`, `ORDER BY` keys must be in the select list, as in standard SQL.
- `x IN (...)` follows SQL's `NULL` rules: `3 NOT IN (1, NULL)` is `NULL`, not `TRUE`, so such a filter returns no rows.
- `LIKE` supports `%` and `_`, is case-sensitive, and uses a linear-time matcher with no regular expressions, so a pattern like `%a%a%a...b` can't cause catastrophic backtracking.
- `CASE` (searched and simple forms) only evaluates the branch it picks, so `CASE WHEN x = 0 THEN 0 ELSE 1 / x END` never divides by zero.

### Grouping and aggregates

```sql
SELECT city, COUNT(*) AS customers, MAX(age) AS oldest
FROM customers
GROUP BY city
HAVING COUNT(*) >= 2
ORDER BY city
```

```
+--------+-----------+--------+
| city   | customers | oldest |
+--------+-----------+--------+
| Mumbai |         2 |     37 |
| Pune   |         2 |     34 |
+--------+-----------+--------+
2 rows
```

- A `HashAggregate` operator groups rows in a hash table and keeps one accumulator per aggregate per group. Groups come out in the order their first row was seen.
- Expressions above the aggregation (select list, `HAVING`, `ORDER BY`) are rewritten so that every group key and aggregate call becomes a column of the aggregate's output. A column left over is reported: `Column 'name' must appear in GROUP BY or be used in an aggregate function`.
- `COUNT(x)`, `SUM`, `AVG`, `MIN` and `MAX` skip `NULL`s; `NULL` keys form one group. With no `GROUP BY`, an empty table still gives one row (`COUNT(*)` is 0, `SUM` is `NULL`).
- `SUM` of integers raises an error on overflow, and `SUM`/`AVG` of doubles use Kahan summation so adding 0.1 ten thousand times gives 1000.0.
- `GROUP BY` takes expressions (`GROUP BY CASE WHEN ... END`) or select-list positions (`GROUP BY 1`). Aggregates in `WHERE`, `GROUP BY` or inside another aggregate are rejected with a clear message.

### Joins

```sql
SELECT c.city, SUM(o.amount) AS total, COUNT(*)
FROM orders o
JOIN customers c ON o.customer_id = c.id
GROUP BY c.city
ORDER BY total DESC
```

- The planner splits the `ON` condition at its top-level `AND`s. Each `left = right` part whose sides come from different tables and have the same type becomes a hash key. Anything else (`<`, `OR`, a filter on one table) is checked on each candidate pair as a residual condition.
- **Hash join** (when there is at least one key): builds a hash table on the right input, then streams the left input and looks each row up, so the cost is O(left + right) instead of O(left x right). Rows with a `NULL` key never match, because `NULL = NULL` is not true.
- **Nested-loop join** handles any other condition, and `CROSS JOIN`.
- `LEFT JOIN` returns a left row with `NULL`s on the right when nothing matches, including when only the residual part of `ON` fails.
- Joins are left-deep, so `a JOIN b ... JOIN c ...` joins `a` and `b` first. Self-joins work with aliases; using the same name twice, or an unqualified column that exists in both tables, is reported as an error.
- A randomized test runs the same join through both algorithms on data with duplicates and `NULL`s and checks that they agree.

### Subqueries and `WITH`

```sql
WITH big AS (SELECT customer_id, amount FROM orders WHERE amount > 4000)
SELECT c.name, b.amount
FROM big b JOIN customers c ON b.customer_id = c.id
WHERE c.age > (SELECT AVG(age) FROM customers)
  AND c.id IN (SELECT id FROM customers WHERE premium)
```

- **`IN (SELECT ...)`** runs the subquery once and hashes its values. It follows SQL's `NULL` rules: if the value is not found and the subquery returned a `NULL`, the answer is unknown, so `x NOT IN (...)` filters out every row when the list holds a `NULL`. Over an empty subquery `IN` is false and `NOT IN` is true.
- **`EXISTS (SELECT ...)`** is true when the subquery returns at least one row.
- **Scalar subqueries** like `(SELECT MAX(amount) FROM orders)` can be used anywhere a value can. They must return one column; no rows gives `NULL`, and more than one row is an error.
- Each subquery runs at most once per query and its result is cached. `EXPLAIN` plans subqueries but never runs them.
- **`WITH name AS (...)`** defines a named query that the main query, later `WITH` queries and subqueries can read like a table, with or without an alias. A `WITH` name hides a table of the same name. `EXPLAIN` shows it as `CteScan(name)` with the named query's plan below it.
- **Correlated subqueries** (ones that use a column of the outer query, such as `WHERE o.customer_id = c.id`) are not supported yet, and say so: `Correlated subqueries are not supported yet: the subquery uses c.id from the outer query`.

Other rules: integer arithmetic raises an error on overflow instead of wrapping around, `7 / 2` is `3` while `7 / 2.0` is `3.5`, and dividing by zero is an error. Built-in functions so far: `UPPER`, `LOWER`, `LENGTH`, `TRIM`, `SUBSTR` (also `SUBSTRING`), `REPLACE`, `ABS`, `ROUND`, `COALESCE`, `NULLIF`. `SUBSTR` uses 1-based character positions like PostgreSQL, so `SUBSTR('hello', 0, 3)` is `'he'`.

## Interactive shell

```bash
mvn package
java -jar target/minisql.jar data
```

```
minisql: a SQL engine over the CSV files in /home/you/minisql/data
End statements with ;  Type .help for commands, .quit to leave.
minisql> SELECT city, COUNT(*) AS n
      ->   FROM customers GROUP BY city ORDER BY n DESC LIMIT 2;
+--------+---+
| city   | n |
+--------+---+
| Mumbai | 2 |
| Pune   | 2 |
+--------+---+
2 rows
minisql> .schema orders
orders (id INT, customer_id INT, product TEXT, quantity INT, amount DOUBLE, ordered_on TEXT)  -- 10 rows
```

- Statements end with `;` and can span lines. A `;` inside a string, a quoted name or a comment does not end the statement.
- Commands: `.tables`, `.schema [table]`, `.timer on|off` (time each statement), `.optimizer on|off`, `.help`, `.quit` (or Ctrl+D).
- Errors are printed and the shell keeps going. Syntax errors point at the exact spot with a caret.
- Scripts can be piped in: `java -jar target/minisql.jar data < script.sql`. The exit status is 1 if any statement failed.

## Benchmark

```bash
mvn package
java -cp target/minisql.jar com.minisql.bench.Benchmark [--customers 10000] [--orders 200000] [--runs 5]
```

It generates 10,000 customers and 200,000 orders from a fixed seed, then reports the median time of each query with the optimizer on and off (after two warm-up runs) and checks that both give the same answer. On a 4-core cloud VM with Java 21:

10,000 customers, 200,000 orders. Loading both CSV files: 394 ms

| Query | Rows | Optimizer on | Optimizer off |
|---|---:|---:|---:|
| Scan and filter | 1 | 10 ms | 8.16 ms |
| Group by, top 10 | 10 | 31 ms | 23 ms |
| Hash join + group by | 8 | 42 ms | 36 ms |
| Join, filters on both sides | 13,032 | 11 ms | 29 ms |
| Comma join (needs the optimizer) | 1 | 10 ms | not run (nested loop over every pair) |
| NOT IN subquery | 1 | 7.34 ms | 5.15 ms |
| Distinct + sort | 12 | 17 ms | 17 ms |
| Sort, top 100 | 100 | 8.12 ms | 5.71 ms |

What the numbers show:

- **The optimizer pays off on joins.** Moving `c.age > 60` and `o.quantity = 1` below the join makes it about 2.5 times faster. For `FROM orders o, customers c WHERE o.customer_id = c.id`, the optimizer turns the cross product into a hash join: 10 ms instead of a nested loop over 2 billion pairs, which is why that run is skipped with the optimizer off.
- **It costs a little on simple queries.** Every query is planned twice (once as written, so errors are reported exactly as written, then optimized), and projection pruning copies each scanned row into a narrower array. Since tables are already in memory, that copy is pure overhead for a plain scan. It saves memory when rows are held, as in a hash join's build side or a sort.
- **The benchmark found two slow spots, both fixed on Day 13.** Comparing two doubles went through `BigDecimal` (exact, but slow), so sorting 200,000 rows took 1.36 s. Doubles are now compared directly, and so are integers and doubles below 2^53, where the conversion is exact. Then `ORDER BY ... LIMIT n` now keeps only the best `n + offset` rows in a heap (shown as `Sort(...; top n)` in `EXPLAIN`) instead of sorting everything. The top-100 query went from 1,364 ms to 8 ms, and a randomized test checks that the heap gives exactly the rows a full stable sort gives.

## Build and test

Requires Java 21 and Maven.

```bash
mvn verify
```

### Checking answers against a real database

Hand-written tests only check the cases someone thought of, so minisql is also tested against [H2](https://h2database.com), a mature Java SQL database (a test-only dependency; the engine itself has none).

- For each of 40 seeds, the test creates three random tables in both engines, using minisql's own `CREATE TABLE` and `INSERT`, with duplicates, `NULL`s and sometimes no rows at all.
- It then generates 30 random, type-correct queries per seed: filters, `LIKE`, `IN`, `BETWEEN`, `CASE`, functions, inner, left and cross joins (up to three tables), `GROUP BY` with `HAVING`, `DISTINCT`, `ORDER BY` with `LIMIT`/`OFFSET`, `IN`/`EXISTS`/scalar subqueries and `WITH` queries.
- Each query is written once for each engine. The two versions differ only where H2 spells the same meaning differently: decimal literals are cast to `DOUBLE PRECISION`, `ORDER BY` adds `NULLS LAST` (minisql's rule), and `AVG` of integers is cast to a double.
- Every answer must match H2's, as a multiset of rows, or in order when there is an `ORDER BY` (which always covers every output column, so the order is fully defined). It must also match minisql with the optimizer turned off.
- A failure prints the seed and both versions of the SQL, so it can be replayed.
- Planting known bugs (`NOT IN` ignoring `NULL`s, `DESC` sorting ascending) fails 17 and 25 of the 40 seeds. On its first run the test found a real bug: `ROUND(15, -1)` returned `15` instead of `20`.

## Project layout

```
src/main/java/com/minisql/
  lexer/    Token, TokenType, Lexer
  parser/   Parser (recursive descent)
  ast/      Select, Cte, CreateTable, ColumnDef, Insert, FromItem, SelectItem, OrderItem, Expr and operators
  types/    DataType, Values (comparison, parsing, display)
  csv/      CsvReader (streaming RFC 4180), CsvWriter
  catalog/  Column, Schema, Table, Catalog, CsvCatalog, CsvTableLoader
  optimizer/ Optimizer, ConstantFolder, OptimizedQuery
  exec/     QueryEngine, ExprCompiler, Subqueries, Functions, Like, AggregatePlan, Aggregates, Joins, PlanPrinter, operators (TableScan, HashJoin, NestedLoopJoin, Filter, Project, HashAggregate, Distinct, Sort, Limit, SingleRow, CteScan)
  shell/    Shell (interactive SQL shell, jar entry point), StatementSplitter
  bench/    Benchmark
  error/    SqlSyntaxException, CsvFormatException, CatalogException, QueryException
```
