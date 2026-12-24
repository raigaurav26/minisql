# minisql build plan

A SQL query engine built in small daily steps. Each day ended with a green build and a commit to `main`. All 14 days are done; the notes at the end say where the build differed from the plan.

| Day | Goal | Done when |
|-----|------|-----------|
| 1 | Project skeleton, CI, hand-written tokenizer | Every token type, comments, escapes and line/column errors are tested |
| 2 | AST and recursive-descent parser for `SELECT ... FROM ... WHERE` | Expressions parse with correct precedence (`OR` < `AND` < `NOT` < comparison < `+ -` < `* / %` < unary) |
| 3 | Values and types, CSV table loader with type inference | `INT`, `DOUBLE`, `TEXT`, `BOOL`, `NULL` inferred per column; quoted CSV fields handled |
| 4 | Expression evaluator and Volcano-style executor (scan, filter, project) | `SELECT name FROM users WHERE age > 30` runs on a CSV file, with SQL three-valued `NULL` logic |
| 5 | `ORDER BY`, `LIMIT`/`OFFSET`, `DISTINCT`, `LIKE`, `IN`, `BETWEEN`, `CASE` | Sort is stable and `NULL`s sort last |
| 6 | `GROUP BY`, aggregates (`COUNT`, `SUM`, `AVG`, `MIN`, `MAX`), `HAVING` | Hash aggregation, `COUNT(DISTINCT x)` |
| 7 | Joins: nested-loop and hash join, `INNER`, `LEFT`, `CROSS` | Hash join picked for equi-joins |
| 8 | Logical plan, planner and `EXPLAIN` | `EXPLAIN` prints the operator tree |
| 9 | Optimizer rules: constant folding, predicate pushdown, projection pruning | Rule tests show plans before and after, results unchanged |
| 10 | Subqueries (`IN (SELECT ...)`, scalar subqueries) and `WITH` (CTEs) | Correlated subqueries rejected with a clear error |
| 11 | `CREATE TABLE` and `INSERT` writing CSV files | Writes are atomic (temp file + rename) |
| 12 | Differential testing against H2 | Random queries give the same results as H2 |
| 13 | Interactive shell (`minisql>` prompt, table output, timing) and benchmark | README shows a session and benchmark numbers |
| 14 | Polish: README architecture diagram, final review | Clean README, all tests green |

## Design rules

- Plain Java 21, no parser generators, no frameworks. JUnit 5 for tests (H2 only as a test dependency on Day 12).
- Every error points at the line and column of the problem.
- Each stage is a separate package: `lexer`, `parser`, `ast`, `types`, `csv`, `catalog`, `optimizer`, `exec`, plus `shell` and `bench`.

## Where the build differed from the plan

- **Day 8:** no separate logical-plan layer was built. The planner turns the AST straight into operators, and `EXPLAIN` prints that operator tree. The optimizer (Day 9) rewrites the AST instead, which kept every rule small and easy to test.
- **Day 9:** to keep the optimizer from ever changing an error, every query is planned as written first (which reports errors), then planned again after optimizing.
- **Day 11:** a one-column table cannot store `NULL`, because the row would be a blank line in the CSV file. `INSERT` reports this instead of losing the row.
- **Day 12:** the H2 comparison found a real bug on its first run (`ROUND` with negative digits), fixed the same day.
- **Day 13:** the benchmark found two slow spots, both fixed that day: double comparison went through `BigDecimal`, and `ORDER BY ... LIMIT` sorted every row. The top-100 query went from 1.36 s to 8 ms.
