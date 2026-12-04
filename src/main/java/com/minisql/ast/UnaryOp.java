package com.minisql.ast;

public enum UnaryOp {
    NEGATE("-"),
    PLUS("+"),
    NOT("NOT");

    private final String symbol;

    UnaryOp(String symbol) {
        this.symbol = symbol;
    }

    public String symbol() {
        return symbol;
    }
}
