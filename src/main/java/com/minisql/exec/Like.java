package com.minisql.exec;

/**
 * SQL {@code LIKE} matching: {@code %} matches any run of characters (including none),
 * {@code _} matches exactly one character, everything else matches itself, case-sensitively.
 *
 * <p>Works on Unicode code points, so {@code _} matches one character even outside the Basic
 * Multilingual Plane. Uses greedy matching with a single backtrack point, which runs in
 * O(text x pattern) time in the worst case and never blows up the way a naive recursive matcher
 * or a regular expression with nested wildcards can.
 */
final class Like {

    private Like() {
    }

    static boolean matches(String text, String pattern) {
        int[] s = text.codePoints().toArray();
        int[] p = pattern.codePoints().toArray();
        int i = 0;
        int j = 0;
        int star = -1;
        int mark = 0;
        while (i < s.length) {
            if (j < p.length && p[j] != '%' && (p[j] == '_' || p[j] == s[i])) {
                i++;
                j++;
            } else if (j < p.length && p[j] == '%') {
                star = j++;
                mark = i;
            } else if (star >= 0) {
                j = star + 1;
                i = ++mark;
            } else {
                return false;
            }
        }
        while (j < p.length && p[j] == '%') {
            j++;
        }
        return j == p.length;
    }
}
