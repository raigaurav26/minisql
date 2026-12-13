package com.minisql.exec;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Groups input rows by key with a hash table and computes aggregates per group. Output rows are
 * the key values followed by the aggregate results, one row per group, in order of each group's
 * first row. With no GROUP BY keys there is exactly one group, even for empty input, so
 * {@code SELECT COUNT(*) FROM empty} returns 0.
 */
public final class HashAggregate implements Operator {

    private final Operator child;
    private final List<CompiledExpr> keys;
    private final List<Aggregates.Spec> aggregates;
    private final List<BoundColumn> columns;
    private final List<String> aggregateLabels;
    private Iterator<Object[]> output;

    HashAggregate(Operator child, List<CompiledExpr> keys, List<Aggregates.Spec> aggregates, List<BoundColumn> columns,
                  List<String> aggregateLabels) {
        this.aggregateLabels = List.copyOf(aggregateLabels);
        this.child = child;
        this.keys = List.copyOf(keys);
        this.aggregates = List.copyOf(aggregates);
        this.columns = List.copyOf(columns);
    }

    @Override
    public List<Operator> children() {
        return List.of(child);
    }

    @Override
    public List<BoundColumn> columns() {
        return columns;
    }

    @Override
    public String describe() {
        String k = keys.stream().map(CompiledExpr::label).collect(java.util.stream.Collectors.joining(", "));
        return "HashAggregate(" + (keys.isEmpty() ? "" : "group by " + k + (aggregateLabels.isEmpty() ? "" : "; "))
                + String.join(", ", aggregateLabels) + ")";
    }

    @Override
    public void open() {
        child.open();
        Map<RowKey, Aggregates.Accumulator[]> groups = new LinkedHashMap<>();
        Object[] row;
        while ((row = child.next()) != null) {
            Object[] key = new Object[keys.size()];
            for (int i = 0; i < key.length; i++) {
                key[i] = keys.get(i).evaluate(row);
            }
            Aggregates.Accumulator[] accs = groups.computeIfAbsent(RowKey.of(key), k -> newAccumulators());
            for (Aggregates.Accumulator a : accs) {
                a.add(row);
            }
        }
        if (groups.isEmpty() && keys.isEmpty()) {
            groups.put(new RowKey(new Object[0]), newAccumulators());
        }
        List<Object[]> rows = new ArrayList<>(groups.size());
        for (Map.Entry<RowKey, Aggregates.Accumulator[]> g : groups.entrySet()) {
            Object[] key = g.getKey().values();
            Object[] out = new Object[key.length + aggregates.size()];
            System.arraycopy(key, 0, out, 0, key.length);
            Aggregates.Accumulator[] accs = g.getValue();
            for (int i = 0; i < accs.length; i++) {
                out[key.length + i] = accs[i].result();
            }
            rows.add(out);
        }
        output = rows.iterator();
    }

    private Aggregates.Accumulator[] newAccumulators() {
        Aggregates.Accumulator[] accs = new Aggregates.Accumulator[aggregates.size()];
        for (int i = 0; i < accs.length; i++) {
            accs[i] = aggregates.get(i).factory().get();
        }
        return accs;
    }

    @Override
    public Object[] next() {
        return output.hasNext() ? output.next() : null;
    }

    @Override
    public void close() {
        output = null;
        child.close();
    }
}
