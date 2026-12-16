package com.minisql.optimizer;

import com.minisql.ast.Select;

import java.util.List;
import java.util.Map;

/**
 * The optimizer's output: a rewritten query plus, for each table (by its alias or name), the
 * columns the query actually uses. A table missing from {@code scanColumns} keeps all columns.
 *
 * @param rulesApplied short names of the rules that changed something, for EXPLAIN
 */
public record OptimizedQuery(Select select, Map<String, List<String>> scanColumns, List<String> rulesApplied) {
    public OptimizedQuery {
        scanColumns = Map.copyOf(scanColumns);
        rulesApplied = List.copyOf(rulesApplied);
    }
}
