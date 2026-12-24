package com.nekolaska.compiler;

import com.nekolaska.compiler.JavaCallPlan.Dispatch;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import java.util.List;

import static com.nekolaska.compiler.LuaDescriptors.*;
import static org.objectweb.asm.Opcodes.*;

/** Writes dynamic calls in Lua evaluation order. Operand emission belongs to the
 * current function, while dispatch selection belongs to the unit's JavaCallPlan. */
final class CallEmitter {
    interface Operands {
        void value(Value expr);
        void tuple(List<Value> items);
        void prepend();
        void mark(Span span);
        void member(String name);
        void shortString(String bytes);
    }

    private static final String JAVA_CALL = "org/luajvm/bind/CompiledJavaCall";
    private final MethodVisitor out;
    private final Operands operands;
    private final JavaCallPlan plan;

    CallEmitter(MethodVisitor out, Operands operands, JavaCallPlan plan) {
        this.out = out;
        this.operands = operands;
        this.plan = plan;
    }

    void apply(Value.Apply call) {
        out.visitVarInsn(ALOAD, 0);
        var dispatch = plan.dispatch(call);
        if (dispatch == Dispatch.GUARDED) {
            var field = (Value.MemberRead) call.getCallee();
            operands.value(field.getReceiver());
            operands.mark(field.getSpan());
            lookup(field.getName(), dispatch);
        } else operands.value(call.getCallee());
        operands.tuple(call.getArguments());
        operands.mark(call.getSpan());
        invoke(call.getResults(), dispatch);
    }

    void method(Value.Method call) {
        var dispatch = plan.dispatch(call);
        out.visitVarInsn(ALOAD, 0);
        operands.value(call.getReceiver());
        // One receiver for self, one for methodTarget and one for lookup.
        // Only ':' may mark a bound Java method; '.' can pass the receiver as data.
        out.visitInsn(DUP);
        out.visitInsn(DUP);
        operands.mark(call.getSpan());
        lookup(call.getName(), dispatch);
        out.visitMethodInsn(INVOKESTATIC, VM + "LuaCall", "methodTarget", "(" + V + V + ")" + V, false);
        out.visitInsn(SWAP);
        // Retain the original receiver as self even if the arguments mutate its method.
        operands.tuple(call.getArguments());
        operands.prepend();
        operands.mark(call.getSpan());
        invoke(call.getResults(), dispatch);
    }

    void safe(Value.SafeCall call) {
        var dispatch = plan.dispatch(call);
        operands.value(call.getReceiver());
        out.visitInsn(DUP);
        out.visitMethodInsn(INVOKEVIRTUAL, VALUE, "isnil", "()Z", false);
        var end = new Label();
        // Nil is itself a one-element Varargs, even in an open return position.
        out.visitJumpInsn(IFNE, end);
        out.visitVarInsn(ALOAD, 0);
        out.visitInsn(SWAP);
        lookup(call.getName(), dispatch);
        operands.tuple(call.getArguments());
        operands.mark(call.getSpan());
        invoke(call.getResults(), dispatch);
        out.visitLabel(end);
    }

    private void lookup(String key, Dispatch dispatch) {
        if (dispatch != Dispatch.GUARDED) {
            operands.member(key);
            return;
        }
        // Only the short ASCII member key can be pooled, never a bound receiver.
        operands.shortString(key);
        out.visitVarInsn(ALOAD, 0);
        out.visitMethodInsn(INVOKESTATIC, JAVA_CALL, "lookup", "(" + V + V + "L" + GLOBALS + ";)" + V, false);
    }

    // Stack: globals, callee, arguments. The guard runs after argument effects.
    void invoke(Results results, Dispatch dispatch) {
        String owner = dispatch == Dispatch.LUA ? VM + "LuaCall" : JAVA_CALL;
        String method = dispatch == Dispatch.GUARDED ? "invokeKnown" : "invokeCompiled";
        out.visitMethodInsn(INVOKESTATIC, owner, method, "(L" + GLOBALS + ";" + V + A + ")" + A, false);
        if (results != Results.OPEN) out.visitMethodInsn(INVOKEVIRTUAL, ARGS, "arg1", "()" + V, false);
    }
}
