package com.minisql.exec;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Prints an operator tree, one operator per line:
 * <pre>
 * Project(name)
 * └─ Filter(age > 30)
 *    └─ TableScan(customers)
 * </pre>
 * Operators wrapped for EXPLAIN ANALYZE also show their row count and inclusive time.
 */
public final class PlanPrinter {

    private PlanPrinter() {
    }

    public static List<String> lines(Operator root) {
        List<String> out = new ArrayList<>();
        print(root, "", "", out);
        return out;
    }

    private static void print(Operator op, String firstPrefix, String restPrefix, List<String> out) {
        String line = firstPrefix + op.describe();
        if (op instanceof Analyzed a) {
            line += String.format(Locale.ROOT, "  [rows=%d, time=%.3f ms]", a.rows(), a.nanos() / 1e6);
        }
        out.add(line);
        List<Operator> children = op.children();
        for (int i = 0; i < children.size(); i++) {
            boolean last = i == children.size() - 1;
            print(children.get(i), restPrefix + (last ? "└─ " : "├─ "), restPrefix + (last ? "   " : "│  "), out);
        }
    }
}
