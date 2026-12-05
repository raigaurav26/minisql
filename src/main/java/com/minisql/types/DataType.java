package com.minisql.types;

import java.util.Locale;

/**
 * Column types. Values are plain Java objects:
 * <ul>
 *   <li>{@link #INT}: {@link Long}</li>
 *   <li>{@link #DOUBLE}: {@link Double}</li>
 *   <li>{@link #TEXT}: {@link String}</li>
 *   <li>{@link #BOOL}: {@link Boolean}</li>
 * </ul>
 * SQL NULL is Java {@code null} and belongs to every type.
 */
public enum DataType {
    INT(Long.class),
    DOUBLE(Double.class),
    TEXT(String.class),
    BOOL(Boolean.class);

    private final Class<?> javaType;

    DataType(Class<?> javaType) {
        this.javaType = javaType;
    }

    public Class<?> javaType() {
        return javaType;
    }

    public boolean isNumeric() {
        return this == INT || this == DOUBLE;
    }

    /** Type name as written in a CSV header such as {@code age:int}. Accepts common synonyms. */
    public static DataType fromName(String name) {
        return switch (name.trim().toLowerCase(Locale.ROOT)) {
            case "int", "integer", "long", "bigint" -> INT;
            case "double", "float", "real", "decimal", "numeric" -> DOUBLE;
            case "text", "string", "varchar" -> TEXT;
            case "bool", "boolean" -> BOOL;
            default -> throw new IllegalArgumentException("Unknown type '" + name.trim() + "' (use int, double, text or bool)");
        };
    }
}
