package org.luajvm.bind;

import com.nekolaska.rules.JavaCallRules;
import com.nekolaska.rules.JavaCallRules.Operation;
import org.luajvm.core.Globals;
import org.luajvm.core.LuaErrors;
import org.luajvm.core.LuaFunction;
import org.luajvm.core.LuaInteger;
import org.luajvm.core.LuaString;
import org.luajvm.core.LuaThread;
import org.luajvm.core.LuaValue;
import org.luajvm.core.Varargs;
import org.luajvm.vm.LuaCall;
import org.luajvm.vm.LuaIndex;
import org.luajvm.vm.LuaVM;

import java.lang.reflect.Modifier;
import java.util.Collection;
import java.util.List;
import java.util.Queue;

/** Class backend entry for guarded Java operations. Each adapter is owned by its bound
 * method, never by a global name cache. Keep the ordinary Lua frame and hook path. */
public final class CompiledJavaCall extends LuaFunction {
    private final JavaObject receiver;
    private final JavaMethod method;
    private final int self;
    private final Operation op;
    private final Class<?> owner;

    private CompiledJavaCall(JavaObject receiver, JavaMethod method, int self, Operation op) {
        this.owner = receiver.udatamem.getClass();
        this.receiver = receiver;
        this.method = method;
        this.self = self;
        this.op = op;
    }

    static boolean supports(JavaObject receiver) {
        Object value = receiver.udatamem;
        return value != null && JavaCallRules.owner(value.getClass()) != null;
    }

    static CompiledJavaCall resolve(JavaObject receiver, LuaValue member, int self) {
        Class<?> type = receiver.udatamem.getClass();
        JavaMethod method;
        if (member instanceof JavaMethod single) method = single;
        else if (member instanceof JavaMethod.Overload group && group.methods.length > 0)
            method = group.methods[0];
        else return null;
        Operation op = JavaCallRules.resolve(JavaCallRules.owner(type), method.method.getName());
        if (op == null) return null;
        if (member instanceof JavaMethod.Overload group) {
            if (op.parameter == String.class) {
                // String scores are by tag. Check the real argument tag again before each call.
                method = ExecutableBinding.select(group.methods, LuaValue.valueOf(""));
            } else {
                method = null;
                for (var candidate : group.methods) {
                    if (!candidate.params.accepts(op.arity())) continue;
                    if (method != null) return null; // Value-dependent overload.
                    method = candidate;
                }
            }
        }
        if (method == null || method.params.varargs != null || method.params.fixedargs.length != op.arity()
                || op.parameter != null && method.parameter(0) != op.parameter) return null;
        var actual = method.method;
        if (Modifier.isStatic(actual.getModifiers()) || !actual.getName().equals(op.method)
                || !actual.getDeclaringClass().isAssignableFrom(type)) return null;
        if (actual.getReturnType() != op.result &&
                !(actual.isBridge() && actual.getReturnType().isAssignableFrom(op.result))) return null;
        return new CompiledJavaCall(receiver, method, self, op);
    }

    private static boolean active(Globals globals) {
        LuaThread thread = globals.running;
        return Globals.currentExecution() == globals && thread != null && thread.hookmask == 0
                && thread.nCcalls < Globals.LUAI_MAXCCALLS - 1;
    }

    /** Called before evaluating arguments. Only bypass the default __index
     * trampoline, never a user metatable or the underlying Java member resolver. */
    public static LuaValue lookup(LuaValue receiver, LuaValue key, Globals globals) {
        if (receiver instanceof JavaObject obj && active(globals)
                && supports(obj)
                && (obj.owner() == null || obj.owner() == globals)
                && (obj.getClass() == JavaCollection.class || obj.getClass() == JavaObject.class)
                && obj.hasDefaultJavaIndex()) {
            LuaValue bound = obj.cachedMethod(key);
            return bound != null ? bound : obj.get(key);
        }
        return LuaIndex.finishGet(receiver, key);
    }

    private boolean accepts(Varargs args) {
        return args.narg() == self + method.params.fixedargs.length
                && receiver.udatamem.getClass() == owner
                && (op.parameter != String.class || args.arg(self + 1) instanceof LuaString);
    }

    /** The compiler identified a construction site, but java.new, the receiver or the
     * function may have changed. Recheck the actual target after argument effects. */
    public static Varargs invokeKnown(Globals globals, LuaValue target, Varargs args) {
        if (target instanceof JavaMethod.JavaOOMethod bound && active(globals)) {
            CompiledJavaCall site = bound.compiledCall();
            if (site != null && site.accepts(args)) {
                globals.running.pollCancellation();
                bound.bindGlobals(globals);
                site.bindGlobals(globals);
                return LuaCall.callJavaBinding(site, args);
            }
        }
        return LuaCall.invokeCompiled(globals, target, args);
    }

    public static Varargs invokeCompiled(Globals globals, LuaValue target, Varargs args) {
        if (target instanceof JavaMethod.JavaOOMethod bound) {
            CompiledJavaCall site = bound.compiledCall();
            if (site != null && site.accepts(args)) {
                bound.bindGlobals(globals);
                return globals.invoke(site, args);
            }
        }
        return LuaCall.invokeCompiled(globals, target, args);
    }

    @Override public LuaValue[] gcRefs() { return new LuaValue[]{receiver}; }

    @Override public int callOnStack(LuaThread thread, int func, int narg) {
        if (!LIB_CALLONSTACK) return -1;
        LuaValue value = invoke(narg == self ? NIL : thread.stack[func + self + 1]);
        LuaVM.checkStack(thread, 1);
        thread.stack[thread.top++] = value;
        return 1;
    }

    @Override
    public Varargs call(Varargs args) {
        return invoke(args.arg(self + 1));
    }

    @SuppressWarnings("unchecked")
    private LuaValue invoke(LuaValue argument) {
        Object target = receiver.checkuserdata();
        int index = 0;
        if (op.parameter == int.class) {
            if (argument instanceof LuaInteger && (int) argument.tolong() == argument.tolong())
                index = (int) argument.tolong();
            else index = (int) method.params.fixedargs[0].coerce(argument);
        }
        Object value = op.parameter != null && op.parameter != int.class
                ? method.params.fixedargs[0].coerce(argument) : null;
        Object result;
        try {
            switch (op) {
                case SIZE: return LuaInteger.valueOf(((Collection<?>) target).size());
                case IS_EMPTY: return valueOf(((Collection<?>) target).isEmpty());
                case CLEAR: ((Collection<?>) target).clear(); return receiver;
                case ADD: return valueOf(((Collection<Object>) target).add(value));
                case CONTAINS: return valueOf(((Collection<?>) target).contains(value));
                case GET: result = ((List<?>) target).get(index); break;
                case INDEX_OF: return LuaInteger.valueOf(((List<?>) target).indexOf(value));
                case PEEK: result = ((Queue<?>) target).peek(); break;
                case LENGTH: return LuaInteger.valueOf(((StringBuilder) target).length());
                case TO_STRING: result = target.toString(); break;
                case APPEND: result = ((StringBuilder) target).append((String) value); break;
                default: throw new AssertionError(op);
            }
        } catch (Throwable failure) {
            // Match the reflection path's target exception. Never replay a mutation.
            return LuaErrors.error(method.method + " " + failure);
        }
        try { return Coercion.toLua(result); }
        catch (Throwable failure) { return LuaErrors.error("coercion error " + method.method + " " + failure); }
    }
}
