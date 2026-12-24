package org.luajvm.bind;

import org.luajvm.core.Globals;
import org.luajvm.core.LuaError;
import org.luajvm.core.LuaErrors;
import org.luajvm.core.LuaFunction;
import org.luajvm.core.LuaString;
import org.luajvm.core.LuaTable;
import org.luajvm.core.LuaValue;
import org.luajvm.core.Varargs;

import java.lang.reflect.Array;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.function.Predicate;

/**
 * Opt-in access to public JVM and Android APIs. This is not a sandbox.
 * Install on the state owner during trusted page setup. No process-wide exports.
 */
public final class TrustedJava {
    private TrustedJava() {}

    public static void install(Globals state) {
        install(state, null);
    }

    /**
     * Optional export compatibility check, scoped to this state's Java bridge. The predicate sees
     * binary class names (including '$' for nested classes) before initialization. Arrays are checked
     * by their reference component. It does not mediate reflection or methods on supplied instances.
     */
    public static void install(Globals state, Predicate<String> available) {
        JavaLib lib = JavaLib.forGlobals(state);
        if (lib == null || lib.getLuaContext() == null)
            throw new IllegalStateException("Install a page Java context first");
        if (!state.get("java").isnil()) throw new IllegalStateException("Global java already defined");
        lib.classAvailability(available);
        LuaTable api = new LuaTable();
        api.set("bind", function(args -> {
            if (args.narg() != 1) throw new IllegalArgumentException("Expected a class name");
            return lib.bindClassForName(state, args.checkJavaString(1));
        }));
        api.set("new", function(args -> {
            Class<?> type = resolve(lib, args.arg1());
            String signature = args.checkJavaString(2);
            if (!signature.startsWith("(")) throw new IllegalArgumentException("Expected constructor signature");
            JavaConstructor ctor = JavaConstructor.forConstructor(type.getConstructor(parameters(lib, signature)));
            Varargs values = args.subargs(3);
            check(ctor, values);
            return ctor.call(values);
        }));
        api.set("call", function(args -> {
            LuaValue receiver = args.arg1();
            Object object = receiver.checkuserdata();
            boolean isStatic = object instanceof Class;
            Class<?> owner = isStatic ? lib.checkedClass((Class<?>) object) : object.getClass();
            String signature = args.checkJavaString(2);
            Class<?>[] types = parameters(lib, signature);
            String name = signature.substring(0, signature.indexOf('(')).trim();
            Method exact = owner.getMethod(name, types);
            if (isStatic != Modifier.isStatic(exact.getModifiers()))
                throw new IllegalArgumentException("Wrong receiver for " + signature);
            JavaMethod method = JavaMethod.forMethod(exact);
            if (method == null) throw new IllegalArgumentException("Unavailable method " + signature);
            Varargs values = args.subargs(3);
            check(method, values);
            return method.invokeJavaMethod(receiver, values);
        }));
        api.set("proxy", function(args -> {
            if (args.narg() != 2) throw new IllegalArgumentException("Expected interface and handler");
            Class<?> type = resolve(lib, args.arg1());
            if (!type.isInterface()) throw new IllegalArgumentException("Expected interface");
            return lib.createProxy(new Class<?>[]{type}, args.arg(2));
        }));
        api.set("releaseProxy", function(args -> {
            if (args.narg() != 1 || !(lib.getLuaContext() instanceof com.nekolaska.runtime.PageJavaContext page))
                throw new IllegalArgumentException("Expected a page proxy");
            return LuaValue.valueOf(page.releaseProxy(args.arg1().checkuserdata()));
        }));
        state.set("java", api);
    }

    private static Class<?> resolve(JavaLib lib, LuaValue value) throws ClassNotFoundException {
        return value instanceof LuaString ? lib.classForName(value.toJavaString())
                : lib.checkedClass((Class<?>) value.checkuserdata(Class.class));
    }

    private static void check(ExecutableBinding binding, Varargs args) {
        if (MemberSupport.score(binding.params, args) >= Coercion.SCORE_UNCOERCIBLE)
            throw new IllegalArgumentException("Arguments incompatible with " + binding.member);
    }

    private static Class<?>[] parameters(JavaLib lib, String signature) throws ClassNotFoundException {
        int open = signature.indexOf('(');
        if (open < 0 || !signature.endsWith(")") || signature.length() > 4096)
            throw new IllegalArgumentException("Invalid Java signature");
        String params = signature.substring(open + 1, signature.length() - 1).trim();
        if (params.isEmpty()) return new Class<?>[0];
        String[] names = params.split(",", -1);
        if (names.length > 255) throw new IllegalArgumentException("Too many parameters");
        Class<?>[] types = new Class<?>[names.length];
        for (int i = 0; i < types.length; i++) {
            String name = names[i].trim();
            int depth = 0;
            while (name.endsWith("[]")) {
                name = name.substring(0, name.length() - 2);
                if (++depth > 255) throw new IllegalArgumentException("Too many array dimensions");
            }
            Class<?> type = switch (name) {
                case "boolean" -> boolean.class;
                case "byte" -> byte.class;
                case "short" -> short.class;
                case "char" -> char.class;
                case "int" -> int.class;
                case "long" -> long.class;
                case "float" -> float.class;
                case "double" -> double.class;
                default -> lib.classForName(name);
            };
            types[i] = depth == 0 ? type : Array.newInstance(type, new int[depth]).getClass();
        }
        return types;
    }

    private interface Operation {
        Varargs run(Varargs args) throws ReflectiveOperationException;
    }

    private static LuaFunction function(Operation operation) {
        return new LuaFunction() {
            @Override public Varargs call(Varargs args) {
                try {
                    return operation.run(args);
                } catch (LuaError error) {
                    throw error;
                } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                    return LuaErrors.error("Java API: " + e, e);
                }
            }
        };
    }
}
