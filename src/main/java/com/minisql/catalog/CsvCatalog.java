package com.minisql.catalog;

import com.minisql.error.CatalogException;

import java.io.IOException;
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
 */
public final class CsvCatalog implements Catalog {

    private record Cached(Table table, FileTime modified, long size) {
    }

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
