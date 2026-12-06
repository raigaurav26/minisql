package com.minisql.error;

/** A query that parses but cannot be run: unknown column, type error, division by zero, and so on. */
public class QueryException extends RuntimeException {

    public QueryException(String message) {
        super(message);
    }
}
