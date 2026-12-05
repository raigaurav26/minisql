package com.minisql.catalog;

import com.minisql.csv.CsvReader;
import com.minisql.error.CsvFormatException;
import com.minisql.types.DataType;
import com.minisql.types.Values;

import java.io.IOException;
import java.io.Reader;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Loads a CSV file into a {@link Table}.
 *
 * <p>The first record is the header. A header cell may declare a type, {@code age:int}; otherwise
 * the type is inferred from the column's values: the narrowest of INT, DOUBLE, BOOL that every
 * non-empty value fits, else TEXT. Two rules keep inference from losing data:
 * <ul>
 *   <li>numbers with leading zeros ({@code 007}, {@code 0412}) make the column TEXT, so codes such
 *       as PIN codes and phone numbers keep their zeros;</li>
 *   <li>a column with no values at all is TEXT.</li>
 * </ul>
 * Empty cells are NULL. A quoted empty cell {@code ""} is an empty string, which makes the
 * column TEXT unless a type is declared.
 */
public final class CsvTableLoader {

    private CsvTableLoader() {
    }

    public static Table load(String tableName, Reader in, String source) throws IOException {
        try (CsvReader csv = new CsvReader(in, source)) {
            List<String> header = csv.next();
            if (header == null) {
                throw new CsvFormatException(source, 1, "File is empty; the first line must be a header");
            }
            int width = header.size();
            String[] names = new String[width];
            DataType[] declared = new DataType[width];
            for (int i = 0; i < width; i++) {
                parseHeaderCell(header.get(i), i, names, declared, source);
            }

            List<String[]> raw = new ArrayList<>();
            List<Integer> lines = new ArrayList<>();
            List<String> record;
            while ((record = csv.next()) != null) {
                if (record.size() != width) {
                    throw new CsvFormatException(source, csv.recordLine(),
                            "Expected " + width + " fields but found " + record.size());
                }
                raw.add(record.toArray(new String[0]));
                lines.add(csv.recordLine());
            }

            List<Column> columns = new ArrayList<>(width);
            for (int c = 0; c < width; c++) {
                DataType type = declared[c] != null ? declared[c] : infer(raw, c);
                columns.add(new Column(names[c], type));
            }
            Schema schema = new Schema(columns);

            List<Object[]> rows = new ArrayList<>(raw.size());
            for (int r = 0; r < raw.size(); r++) {
                String[] cells = raw.get(r);
                Object[] row = new Object[width];
                for (int c = 0; c < width; c++) {
                    row[c] = convert(cells[c], columns.get(c), source, lines.get(r));
                }
                rows.add(row);
            }
            return new Table(tableName, schema, rows);
        }
    }

    private static void parseHeaderCell(String cell, int i, String[] names, DataType[] declared, String source) {
        if (cell == null || cell.isBlank()) {
            throw new CsvFormatException(source, 1, "Header column " + (i + 1) + " has no name");
        }
        String name = cell.trim();
        int colon = name.lastIndexOf(':');
        if (colon > 0) {
            try {
                declared[i] = DataType.fromName(name.substring(colon + 1));
                name = name.substring(0, colon).trim();
            } catch (IllegalArgumentException e) {
                throw new CsvFormatException(source, 1, "Header '" + cell + "': " + e.getMessage());
            }
        }
        names[i] = name.toLowerCase(Locale.ROOT);
        for (int j = 0; j < i; j++) {
            if (names[j].equals(names[i])) {
                throw new CsvFormatException(source, 1, "Duplicate column name '" + names[i] + "'");
            }
        }
    }

    /** Narrowest type that fits every non-null value in the column. */
    static DataType infer(List<String[]> rows, int column) {
        boolean anyValue = false;
        boolean allInt = true;
        boolean allDecimal = true;
        boolean allBool = true;
        for (String[] row : rows) {
            String v = row[column];
            if (v == null) {
                continue;
            }
            anyValue = true;
            String t = v.trim();
            boolean leadingZero = hasLeadingZero(t);
            allInt &= !leadingZero && Values.isInteger(t);
            allDecimal &= !leadingZero && Values.isDecimal(t);
            allBool &= Values.isBoolean(t);
            if (!allInt && !allDecimal && !allBool) {
                return DataType.TEXT;
            }
        }
        if (!anyValue) {
            return DataType.TEXT;
        }
        if (allInt) {
            return DataType.INT;
        }
        if (allDecimal) {
            return DataType.DOUBLE;
        }
        return allBool ? DataType.BOOL : DataType.TEXT;
    }

    /** {@code 007} or {@code -01} but not {@code 0}, {@code 0.5} or {@code 0e3}. */
    private static boolean hasLeadingZero(String t) {
        int i = t.startsWith("-") || t.startsWith("+") ? 1 : 0;
        return t.length() > i + 1 && t.charAt(i) == '0' && Character.isDigit(t.charAt(i + 1));
    }

    private static Object convert(String cell, Column column, String source, int line) {
        if (cell == null) {
            return null;
        }
        if (column.type() != DataType.TEXT && cell.isBlank()) {
            return null;
        }
        try {
            return Values.parse(cell, column.type());
        } catch (IllegalArgumentException e) {
            throw new CsvFormatException(source, line, "Column '" + column.name() + "': " + e.getMessage());
        }
    }
}
