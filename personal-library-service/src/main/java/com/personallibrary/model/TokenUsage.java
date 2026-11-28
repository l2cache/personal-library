package com.personallibrary.model;

/** Token counts of one model request; a component is null when the vendor does not report it. */
public record TokenUsage(Integer input, Integer output, Integer cacheRead, Integer cacheWrite, Integer reasoning) {

    public static final TokenUsage NONE = new TokenUsage(null, null, null, null, null);

    /** Sums two usages; a component is null only when it is null in both. */
    public TokenUsage plus(TokenUsage other) {
        return new TokenUsage(add(input, other.input), add(output, other.output), add(cacheRead, other.cacheRead),
                add(cacheWrite, other.cacheWrite), add(reasoning, other.reasoning));
    }

    private static Integer add(Integer a, Integer b) {
        if (a == null) {
            return b;
        }
        return b == null ? a : Integer.valueOf(a + b);
    }

    public static TokenUsage of(int input, int output) {
        return new TokenUsage(input, output, null, null, null);
    }
}
