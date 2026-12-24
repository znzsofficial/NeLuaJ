package com.nekolaska.rules;

/** Numeric overload costs for a known Lua number. Smaller is better. */
public enum JavaIntegral {
    BYTE(Byte.MIN_VALUE, Byte.MAX_VALUE, 1),
    SHORT(Short.MIN_VALUE, Short.MAX_VALUE, 1),
    CHAR(Character.MIN_VALUE, Character.MAX_VALUE, 2),
    INT(Integer.MIN_VALUE, Integer.MAX_VALUE, 0),
    LONG(Long.MIN_VALUE, Long.MAX_VALUE, 3),
    FLOAT(Long.MIN_VALUE, Long.MAX_VALUE, 128),
    DOUBLE(Long.MIN_VALUE, Long.MAX_VALUE, 128);

    public static final int REJECT = 0x10000;
    private static final int FLOATING_TO_INTEGER = 0x20;
    private static final int WRONG_TYPE = 0x100;
    private final long min, max;
    private final int cost;

    JavaIntegral(long min, long max, int cost) {
        this.min = min;
        this.max = max;
        this.cost = cost;
    }

    public int score(long value) {
        return value < min || value > max ? REJECT : cost;
    }

    /**
     * Scores a Lua float, including whole-valued floats. Loss of float precision (256)
     * and out-of-range integral conversions (288) are penalties, not {@link #REJECT}.
     * Direct conversion of a single signature does not require a score.
     */
    public int scoreFloating(double value) {
        if (this == FLOAT) return Double.isNaN(value) || value == (float) value ? 0 : WRONG_TYPE;
        if (this == DOUBLE) return value == (long) value || value == (float) value ? 1 : 0;

        // Compare before truncating; promoting Long.MAX_VALUE to double preserves the 2^63 boundary.
        if (Double.isNaN(value) || value < min || value > max) return WRONG_TYPE + FLOATING_TO_INTEGER;
        return FLOATING_TO_INTEGER + (this == CHAR ? 2 : 0) + (value == (long) value ? 0 : 1);
    }

    public static JavaIntegral target(String name) {
        switch (name) {
            case "byte": case "java.lang.Byte": return BYTE;
            case "short": case "java.lang.Short": return SHORT;
            case "char": case "java.lang.Character": return CHAR;
            case "int": case "java.lang.Integer": return INT;
            case "long": case "java.lang.Long": return LONG;
            case "float": case "java.lang.Float": return FLOAT;
            case "double": case "java.lang.Double": return DOUBLE;
            default: return null;
        }
    }
}
