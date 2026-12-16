package com.minisql.ast;

import java.util.Objects;

/** Something rows come from: a table or a join of two from-items. */
public sealed interface FromItem {

    String toSql();

    /** {@code orders} or {@code orders AS o}. The alias is {@code null} when absent. */
    record TableRef(String name, String alias) implements FromItem {
        public TableRef {
            Objects.requireNonNull(name, "name");
        }

        /** The name other parts of the query use for this table: the alias if there is one. */
        public String visibleName() {
            return alias != null ? alias : name;
        }

        @Override
        public String toSql() {
            return alias == null ? Names.quote(name) : Names.quote(name) + " AS " + Names.quote(alias);
        }
    }

    /** {@code left [INNER|LEFT|CROSS] JOIN right [ON condition]}. CROSS joins have no condition. */
    record Join(FromItem left, FromItem right, JoinType type, Expr condition) implements FromItem {
        public Join {
            Objects.requireNonNull(left, "left");
            Objects.requireNonNull(right, "right");
            Objects.requireNonNull(type, "type");
            if ((type == JoinType.CROSS) != (condition == null)) {
                throw new IllegalArgumentException(type == JoinType.CROSS
                        ? "CROSS JOIN takes no ON condition" : type + " JOIN needs an ON condition");
            }
        }

        @Override
        public String toSql() {
            String sql = left.toSql() + " " + type.name() + " JOIN " + right.toSql();
            return condition == null ? sql : sql + " ON " + condition.toSql();
        }
    }

    /**
     * Rows of {@code source} that satisfy {@code condition}. The parser never produces this: the
     * optimizer creates it when it pushes a WHERE condition down to a table or join input.
     */
    record Filtered(FromItem source, Expr condition) implements FromItem {
        public Filtered {
            Objects.requireNonNull(source, "source");
            Objects.requireNonNull(condition, "condition");
        }

        @Override
        public String toSql() {
            return "(" + source.toSql() + " FILTER " + condition.toSql() + ")";
        }
    }

    enum JoinType {
        INNER, LEFT, CROSS
    }
}
