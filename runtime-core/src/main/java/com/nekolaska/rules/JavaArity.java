package com.nekolaska.rules;

/** Signature shape only. The runtime still scores values, while the IDE retains all viable types. */
public final class JavaArity {
    private JavaArity() {}

    public static boolean accepts(int declared, boolean varargs, int supplied) {
        return varargs ? declared > 0 && supplied >= declared - 1 : declared == supplied;
    }
}
