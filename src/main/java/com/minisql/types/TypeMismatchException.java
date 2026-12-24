package com.minisql.types;

/** An operation applied to values of types it does not support, such as {@code 'a' < 1}. */
public class TypeMismatchException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public TypeMismatchException(String message) {
        super(message);
    }
}
