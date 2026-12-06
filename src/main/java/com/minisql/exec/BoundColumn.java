package com.minisql.exec;

import com.minisql.types.DataType;

/**
 * A column visible to expressions: the table or alias it came from (may be {@code null}),
 * its name and its type ({@code null} when unknown, as for a bare {@code NULL}).
 */
public record BoundColumn(String table, String name, DataType type) {
}
