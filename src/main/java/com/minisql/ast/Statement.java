package com.minisql.ast;

/** A complete SQL statement. More statement kinds (CREATE TABLE, INSERT) are added in later steps. */
public sealed interface Statement permits Select, Explain {

    /** SQL text that parses back to an equal statement. */
    String toSql();
}
