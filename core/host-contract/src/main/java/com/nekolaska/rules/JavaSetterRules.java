package com.nekolaska.rules;

/** Names and signature shapes only. Interface visibility and callback conversion stay with the caller. */
public final class JavaSetterRules {
    private JavaSetterRules() {}

    public static String setterName(String key) {
        if (key.isEmpty()) return null;
        return accessorName("set", key);
    }

    public static String getterName(String key, boolean predicate) {
        if (key.isEmpty() || key.equals("class")) return null;
        return accessorName(predicate ? "is" : "get", key);
    }

    private static String accessorName(String prefix, String key) {
        char first = key.charAt(0);
        return Character.isLowerCase(first) ? prefix + Character.toUpperCase(first) + key.substring(1) : prefix + key;
    }

    /** Only suggest keys that round-trip, including getURL -> uRL. */
    public static String getterKey(String method) {
        boolean predicate = method.startsWith("is");
        if (!predicate && !method.startsWith("get")) return null;
        int start = predicate ? 2 : 3;
        if (method.length() <= start || !Character.isUpperCase(method.charAt(start))) return null;
        String key = Character.toLowerCase(method.charAt(start)) + method.substring(start + 1);
        return method.equals(getterName(key, predicate)) ? key : null;
    }

    public static String listenerName(String key) {
        return key.length() > 2 && key.startsWith("on") ? "setOn" + key.substring(2) + "Listener" : null;
    }

    /** Only suggest keys which resolve back to the same method, including setURL -> uRL. */
    public static String propertyKey(String name, boolean listener) {
        if (!name.startsWith("set") || name.length() <= 3 || !Character.isUpperCase(name.charAt(3))) return null;
        if (listener && (!listenerNameShape(name) || name.length() == "setOnListener".length())) return null;
        int end = listener ? name.length() - "Listener".length() : name.length();
        String key = Character.toLowerCase(name.charAt(3)) + name.substring(4, end);
        return name.equals(listener ? listenerName(key) : setterName(key)) ? key : null;
    }

    public static boolean instanceSetter(int count, boolean varargs, boolean isStatic, boolean returnsVoid) {
        return count == 1 && !varargs && !isStatic && returnsVoid;
    }

    /** Check the parameter's interface status separately, after this cheap guard (index lookups can be costly). */
    public static boolean listenerCandidate(String name, int count, boolean varargs, boolean isStatic, boolean returnsVoid) {
        return instanceSetter(count, varargs, isStatic, returnsVoid) && listenerNameShape(name);
    }

    private static boolean listenerNameShape(String name) {
        // Even setOnListener without a shorthand can own a proxy through an explicit call.
        return name.startsWith("setOn") && name.endsWith("Listener");
    }
}
