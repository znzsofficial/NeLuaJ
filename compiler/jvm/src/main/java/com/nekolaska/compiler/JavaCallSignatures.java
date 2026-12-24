package com.nekolaska.compiler;

import com.nekolaska.compiler.JavaCallPlan.Hint;
import com.nekolaska.rules.JavaCallRules;

/**
 * Fixed-arity signatures with matching guarded runtime adapters. Never inspect the
 * build machine's JDK (which can differ from Android), or load project classes.
 * A signature sharing its arity with other overloads requires positive evidence
 * for an exact argument type. Unknown values still use the normal Java bridge.
 */
final class JavaCallSignatures {
    private static final String STRING = "java/lang/String";

    record Target(String owner, boolean boundClass) {
        static final Target TEXT = new Target(STRING, false);

        static Target bind(String name) {
            if (name == null || name.indexOf('/') >= 0) return null;
            String owner = name.replace('.', '/');
            return JavaCallRules.owner(owner) != null ? new Target(owner, true) : null;
        }

        Target construct(String signature, int count) {
            var type = JavaCallRules.owner(owner);
            return boundClass && type != null && type.acceptsConstructor(signature, count)
                    ? new Target(owner, false) : null;
        }
    }

    record Candidate(Hint hint, Target result) {}

    static Candidate resolve(Target receiver, String name, int count, Target first) {
        if (receiver == null || receiver.boundClass() || count > 1) return null;
        var op = JavaCallRules.resolve(JavaCallRules.owner(receiver.owner()), name);
        if (op == null || op.arity() != count || op.parameter == String.class && !Target.TEXT.equals(first))
            return null;
        var next = JavaCallRules.owner(op.result);
        Target result = op.result == String.class ? Target.TEXT :
                next != null ? new Target(next.internalName, false) : null;
        return new Candidate(new Hint(receiver.owner(), name, op.descriptor), result);
    }

    private JavaCallSignatures() {}
}
