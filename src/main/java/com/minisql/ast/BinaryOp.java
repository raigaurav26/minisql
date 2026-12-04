package com.minisql.ast;

public enum BinaryOp {
    OR("OR"),
    AND("AND"),
    EQ("="),
    NOT_EQ("<>"),
    LT("<"),
    LT_EQ("<="),
    GT(">"),
    GT_EQ(">="),
    CONCAT("||"),
    ADD("+"),
    SUBTRACT("-"),
    MULTIPLY("*"),
    DIVIDE("/"),
    MODULO("%");

    private final String symbol;

    BinaryOp(String symbol) {
        this.symbol = symbol;
    }

    public String symbol() {
        return symbol;
    }

    public boolean isComparison() {
        return this == EQ || this == NOT_EQ || this == LT || this == LT_EQ || this == GT || this == GT_EQ;
    }
}
