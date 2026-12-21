package com.minisql.ast;

/** A complete SQL statement. SELECT, EXPLAIN, CREATE TABLE or INSERT. */
public sealed interface Statement permits Select, Explain, CreateTable, Insert {

    /** SQL text that parses back to an equal statement. */
    String toSql();
}
