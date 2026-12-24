package com.nekolaska.rules;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Queue;

/**
 * The fixed JVM surface shared by the Class planner and the guarded Android bridge.
 * Admission uses exact platform classes. Operations apply to an interface, so a
 * reviewed implementation can reuse the same signatures and direct calls.
 * Do not infer APIs from the compiler's JDK or load classes named by project text.
 */
public final class JavaCallRules {
    private JavaCallRules() {}

    public enum Owner {
        ARRAY_LIST(ArrayList.class, true),
        LINKED_LIST(LinkedList.class, false),
        HASH_SET(HashSet.class, true),
        LINKED_HASH_SET(LinkedHashSet.class, true),
        ARRAY_DEQUE(ArrayDeque.class, true),
        BUILDER(StringBuilder.class, true);

        public final Class<?> type;
        public final String internalName;
        private final boolean capacity;

        Owner(Class<?> type, boolean capacity) {
            this.type = type;
            this.internalName = internal(type);
            this.capacity = capacity;
        }

        public boolean acceptsConstructor(String signature, int count) {
            return count == 0 && "()".equals(signature) ||
                    count == 1 && (capacity && "(int)".equals(signature)
                            || this == BUILDER && "(java.lang.String)".equals(signature));
        }
    }

    public enum Operation {
        SIZE(Collection.class, "size", null, int.class),
        IS_EMPTY(Collection.class, "isEmpty", null, boolean.class),
        CLEAR(Collection.class, "clear", null, void.class),
        ADD(Collection.class, "add", Object.class, boolean.class),
        CONTAINS(Collection.class, "contains", Object.class, boolean.class),
        GET(List.class, "get", int.class, Object.class),
        INDEX_OF(List.class, "indexOf", Object.class, int.class),
        PEEK(Queue.class, "peek", null, Object.class),
        APPEND(StringBuilder.class, "append", String.class, StringBuilder.class),
        LENGTH(StringBuilder.class, "length", null, int.class),
        TO_STRING(StringBuilder.class, "toString", null, String.class);

        private final Class<?> family;
        public final String method;
        public final Class<?> parameter, result;
        public final String descriptor;

        Operation(Class<?> family, String method, Class<?> parameter, Class<?> result) {
            this.family = family;
            this.method = method;
            this.parameter = parameter;
            this.result = result;
            this.descriptor = "(" + (parameter == null ? "" : descriptor(parameter)) + ")" + descriptor(result);
        }

        public int arity() { return parameter == null ? 0 : 1; }
    }

    // Cache enum arrays to avoid allocations in the receiver guard.
    private static final class Registry {
        static final Owner[] OWNERS = Owner.values();
        static final Operation[] OPERATIONS = Operation.values();
    }

    public static Owner owner(Class<?> type) {
        for (Owner owner : Registry.OWNERS) if (owner.type == type) return owner;
        return null;
    }

    public static Owner owner(String internalName) {
        for (Owner owner : Registry.OWNERS) if (owner.internalName.equals(internalName)) return owner;
        return null;
    }

    public static Operation resolve(Owner owner, String method) {
        if (owner == null) return null;
        for (Operation op : Registry.OPERATIONS)
            if (op.method.equals(method) && op.family.isAssignableFrom(owner.type)) return op;
        return null;
    }

    private static String internal(Class<?> type) { return type.getName().replace('.', '/'); }
    private static String descriptor(Class<?> type) {
        if (type == int.class) return "I";
        if (type == boolean.class) return "Z";
        if (type == void.class) return "V";
        if (type.isPrimitive() || type.isArray()) throw new AssertionError(type);
        return "L" + internal(type) + ";";
    }
}
