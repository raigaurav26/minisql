package com.minisql.catalog;

import com.minisql.error.CatalogException;

import com.minisql.csv.CsvWriter;

import java.io.IOException;
import java.io.Writer;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.regex.Pattern;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

/**
 * A folder of CSV files where {@code customers.csv} is the table {@code customers}.
 *
 * <p>Tables are loaded on first use and cached. A cached table is reloaded when its file's
 * modification time or size changes. Table names are looked up from the folder listing, never
 * joined into a path, so a name like {@code ../secret} cannot reach files outside the folder.
 *
 * <p>The catalog is writable. {@code CREATE TABLE} makes a new file with a typed header such as
 * {@code id:int,name:text}. {@code INSERT} writes the whole table, old rows and new, to a temporary
 * file in the same folder and then renames it over the old file, so a crash or error part way
 * leaves either the old table or the new one, never half a file. The rewritten header records
 * each column's type, so later inserts cannot change what type a column is inferred to be.
 */
public final class CsvCatalog implements Catalog {

    private record Cached(Table table, FileTime modified, long size) {
    }

    private static final Pattern SAFE_NAME = Pattern.compile("[a-z_][a-z0-9_]*");

    private final Path dir;
    private final Map<Path, Cached> cache = new ConcurrentHashMap<>();

    public CsvCatalog(Path dir) {
        if (!Files.isDirectory(dir)) {
            throw new CatalogException("Data folder does not exist: " + dir);
        }
        this.dir = dir.toAbsolutePath().normalize();
    }

    public Path directory() {
        return dir;
    }

    @Override
    public List<String> tableNames() {
        return List.copyOf(files().keySet());
    }

    @Override
    public Table table(String name) {
        Map<String, Path> files = files();
        Path file = files.get(name);
        if (file == null) {
            file = files.get(name.toLowerCase(Locale.ROOT));
        }
        if (file == null) {
            throw new CatalogException("Table '" + name + "' not found in " + dir.getFileName()
                    + (files.isEmpty() ? " (the folder has no .csv files)" : " (tables: " + String.join(", ", files.keySet()) + ")"));
        }
        return load(name, file);
    }

    @Override
    public synchronized void createTable(String name, List<Column> columns) {
        if (!SAFE_NAME.matcher(name).matches()) {
            throw new CatalogException("Table name '" + name + "' cannot be used as a file name; "
                    + "use letters, digits and _ only, starting with a letter or _");
        }
        if (columns.isEmpty()) {
            throw new CatalogException("A table needs at least one column");
        }
        for (Column c : columns) {
            if (!c.name().strip().equals(c.name())) {
                throw new CatalogException("Column name '" + c.name() + "' must not start or end with spaces");
            }
        }
        if (files().containsKey(name)) {
            throw new CatalogException("Table '" + name + "' already exists");
        }
        Path file = dir.resolve(name + ".csv");
        try (Writer out = Files.newBufferedWriter(file, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW)) {
            new CsvWriter(out).write(header(columns));
        } catch (FileAlreadyExistsException e) {
            throw new CatalogException("Table '" + name + "' already exists");
        } catch (IOException e) {
            throw new CatalogException("Could not create table '" + name + "': " + e.getMessage(), e);
        }
    }

    @Override
    public synchronized void insert(String name, List<Object[]> newRows) {
        Table table = table(name);
        Path file = fileOf(table.name());
        List<Column> columns = table.schema().columns();
        for (Object[] row : newRows) {
            if (row.length != columns.size()) {
                throw new IllegalArgumentException("Row has " + row.length + " values but table has " + columns.size() + " columns");
            }
            for (int c = 0; c < row.length; c++) {
                Object v = row[c];
                if (v != null && !columns.get(c).type().javaType().isInstance(v)) {
                    throw new IllegalArgumentException("Value " + v + " does not fit column " + columns.get(c));
                }
                if (v == null && row.length == 1) {
                    throw new CatalogException("Table '" + table.name() + "' has one column, so it cannot store NULL: "
                            + "the row would be an empty line in the CSV file, and empty lines are skipped");
                }
                if (v instanceof Double d && !Double.isFinite(d)) {
                    throw new CatalogException("Column '" + columns.get(c).name() + "': " + d + " cannot be stored");
                }
            }
        }
        if (newRows.isEmpty()) {
            return;
        }
        List<Object[]> all = new ArrayList<>(table.rows());
        for (Object[] row : newRows) {
            Object[] copy = row.clone();
            for (int c = 0; c < copy.length; c++) {
                // the CSV reader turns every line break inside a value into \n; store it that way now
                if (copy[c] instanceof String text && text.indexOf('\r') >= 0) {
                    copy[c] = text.replace("\r\n", "\n").replace('\r', '\n');
                }
            }
            all.add(copy);
        }
        Path tmp = null;
        try {
            tmp = Files.createTempFile(dir, "." + table.name() + "-", ".tmp");
            try (Writer out = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                CsvWriter csv = new CsvWriter(out);
                csv.write(header(columns));
                for (Object[] row : all) {
                    List<String> fields = new ArrayList<>(row.length);
                    for (Object v : row) {
                        fields.add(v == null ? null : v.toString());
                    }
                    csv.write(fields);
                }
            }
            try {
                Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
            cache.put(file, new Cached(new Table(table.name(), table.schema(), all),
                    Files.getLastModifiedTime(file), Files.size(file)));
        } catch (IOException e) {
            throw new CatalogException("Could not write table '" + table.name() + "': " + e.getMessage(), e);
        } finally {
            if (tmp != null) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException ignored) {
                    // the rename already happened or the write failed; a stray .tmp file is harmless
                }
            }
        }
    }

    private static List<String> header(List<Column> columns) {
        return columns.stream().map(c -> c.name() + ":" + c.type().name().toLowerCase(Locale.ROOT)).toList();
    }

    private Path fileOf(String tableName) {
        Path file = files().get(tableName);
        if (file == null) {
            throw new CatalogException("Table '" + tableName + "' not found in " + dir.getFileName());
        }
        return file;
    }

    private Table load(String name, Path file) {
        try {
            FileTime modified = Files.getLastModifiedTime(file);
            long size = Files.size(file);
            Cached cached = cache.get(file);
            if (cached != null && cached.modified.equals(modified) && cached.size == size) {
                return cached.table;
            }
            Table table;
            try (Reader in = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                table = CsvTableLoader.load(tableName(file), in, file.getFileName().toString());
            }
            cache.put(file, new Cached(table, modified, size));
            return table;
        } catch (IOException e) {
            throw new CatalogException("Could not read table '" + name + "' from " + file.getFileName() + ": " + e.getMessage(), e);
        }
    }

    /** Table name to file, from the folder listing. Keys are file names without {@code .csv}. */
    private Map<String, Path> files() {
        Map<String, Path> result = new TreeMap<>();
        try (Stream<Path> list = Files.list(dir)) {
            list.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".csv"))
                    .forEach(p -> result.putIfAbsent(tableName(p), p));
        } catch (IOException e) {
            throw new CatalogException("Could not list " + dir + ": " + e.getMessage(), e);
        }
        return result;
    }

    private static String tableName(Path file) {
        String fileName = file.getFileName().toString();
        return fileName.substring(0, fileName.length() - 4).toLowerCase(Locale.ROOT);
    }
}
