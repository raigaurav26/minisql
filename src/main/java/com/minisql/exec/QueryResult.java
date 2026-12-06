package com.minisql.exec;

import com.minisql.types.DataType;
import com.minisql.types.Values;

import java.util.List;

/**
 * Rows returned by a query.
 *
 * @param columns column names, in order
 * @param types   column types; an entry is {@code null} when the type is unknown ({@code SELECT NULL})
 * @param rows    the rows, one value per column
 */
public record QueryResult(List<String> columns, List<DataType> types, List<Object[]> rows) {

    public QueryResult {
        columns = List.copyOf(columns);
        types = java.util.Collections.unmodifiableList(new java.util.ArrayList<>(types));
        rows = List.copyOf(rows);
    }

    public int rowCount() {
        return rows.size();
    }

    /** Value at a row and column, both 0-based. */
    public Object get(int row, int column) {
        return rows.get(row)[column];
    }

    /** The result as a text table, numbers right-aligned, followed by the row count. */
    public String format() {
        int n = columns.size();
        int[] width = new int[n];
        for (int c = 0; c < n; c++) {
            width[c] = columns.get(c).length();
            for (Object[] row : rows) {
                width[c] = Math.max(width[c], Values.display(row[c]).length());
            }
        }
        StringBuilder sb = new StringBuilder();
        String border = border(width);
        sb.append(border);
        appendRow(sb, columns.toArray(), width, false);
        sb.append(border);
        for (Object[] row : rows) {
            appendRow(sb, row, width, true);
        }
        if (!rows.isEmpty()) {
            sb.append(border);
        }
        sb.append(rows.size()).append(rows.size() == 1 ? " row" : " rows").append('\n');
        return sb.toString();
    }

    private static String border(int[] width) {
        StringBuilder sb = new StringBuilder("+");
        for (int w : width) {
            sb.append("-".repeat(w + 2)).append('+');
        }
        return sb.append('\n').toString();
    }

    private static void appendRow(StringBuilder sb, Object[] values, int[] width, boolean alignNumbers) {
        sb.append('|');
        for (int c = 0; c < width.length; c++) {
            String text = alignNumbers ? Values.display(values[c]) : (String) values[c];
            String pad = " ".repeat(width[c] - text.length());
            boolean right = alignNumbers && values[c] instanceof Number;
            sb.append(' ').append(right ? pad + text : text + pad).append(" |");
        }
        sb.append('\n');
    }
}
