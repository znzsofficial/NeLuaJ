package com.nekolaska.runtime;

import org.luajvm.bind.Coercion;
import org.luajvm.bind.JavaLib;
import org.luajvm.core.Globals;
import org.luajvm.core.LuaTable;
import org.luajvm.core.LuaValue;
import org.luajvm.core.Varargs;
import org.luajvm.spi.LuaJavaContext;
import org.luajvm.vm.LuaCall;

import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Objects;
import java.util.Set;

/**
 * Per-page interface bridge. Install, create proxies and close only on the page's
 * serialized execution path. External listeners never enter Lua on their caller thread.
 */
public final class PageJavaContext implements LuaJavaContext, AutoCloseable {
    /** A call creates a cold task. Only page-dispatched void events may start it. */
    public interface AsyncHandler {}

    @FunctionalInterface
    public interface Dispatcher {
        void post(LuaValue handler, String method, Object[] args);
    }

    private final ClassLoader loader;
    private Dispatcher dispatcher;
    private Globals state;
    private LuaTable roots;
    private final ReferenceQueue<Listener> collected = new ReferenceQueue<>();
    private final Set<Pin> pins = new HashSet<>();
    private final IdentityHashMap<LuaValue, Integer> counts = new IdentityHashMap<>();

    public PageJavaContext(ClassLoader loader, Dispatcher dispatcher) {
        this.loader = Objects.requireNonNull(loader);
        this.dispatcher = Objects.requireNonNull(dispatcher);
    }

    /** Bare states gain argument conversion without exposing arbitrary class imports. */
    public void install(Globals globals) {
        if (dispatcher == null || state != null) throw new IllegalStateException("Page already installed or closed");
        JavaLib lib = JavaLib.forGlobals(globals);
        if (lib == null) {
            lib = new JavaLib();
            globals.luajavaLib = lib;
        }
        if (lib.getLuaContext() != null) throw new IllegalStateException("Java context already installed");
        state = globals;
        roots = new LuaTable();
        state.registry.rawset(roots, roots);
        lib.setLuaContext(this);
    }

    public static boolean owns(Globals globals, LuaValue handler) {
        JavaLib lib = JavaLib.forGlobals(globals);
        return lib != null && lib.getLuaContext() instanceof PageJavaContext page
                && page.state == globals && page.counts.containsKey(handler);
    }

    @Override public Object createProxy(Class<?>[] interfaces, LuaValue handler) {
        if (state == null) throw new IllegalStateException("Page unavailable");
        if (!handler.isfunction() && !handler.istable()) throw new IllegalArgumentException("Expected function or table");
        // Reclaim Lua GC roots on the owner thread, never on the JVM reference handler.
        Pin old;
        while ((old = (Pin) collected.poll()) != null) {
            pins.remove(old);
            int count = counts.get(old.handler);
            if (count == 1) {
                counts.remove(old.handler);
                roots.rawset(old.handler, LuaValue.NIL);
            } else counts.put(old.handler, count - 1);
        }
        Listener listener = new Listener(new Target(state, handler, dispatcher));
        Object proxy = Proxy.newProxyInstance(loader, interfaces, listener);
        pins.add(new Pin(listener, collected, handler));
        counts.merge(handler, 1, Integer::sum);
        roots.rawset(handler, LuaValue.TRUE);
        return proxy;
    }

    @Override public void close() {
        if (state == null) {
            dispatcher = null;
            return;
        }
        for (Pin pin : pins) {
            Listener listener = pin.get();
            if (listener != null) listener.target = null;
        }
        pins.clear();
        counts.clear();
        state.registry.rawset(roots, LuaValue.NIL);
        roots = null;
        dispatcher = null;
        state = null;
    }

    @Override public ClassLoader getClassLoader() { return loader; }
    @Override public Object getApplication() { return null; }
    @Override public Object override(Class<?> type, Varargs args) {
        throw new UnsupportedOperationException("Only Java interfaces are supported");
    }

    private static final class Pin extends WeakReference<Listener> {
        final LuaValue handler;
        Pin(Listener listener, ReferenceQueue<Listener> queue, LuaValue handler) {
            super(listener, queue);
            this.handler = handler;
        }
    }

    private record Target(Globals state, LuaValue handler, Dispatcher dispatcher) {}

    private static final class Listener implements InvocationHandler {
        volatile Target target;

        Listener(Target target) { this.target = target; }

        @Override public Object invoke(Object proxy, Method method, Object[] args) {
            if (method.getDeclaringClass() == Object.class) {
                return switch (method.getName()) {
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> "LuaListener@" + Integer.toHexString(System.identityHashCode(proxy));
                    default -> throw new IllegalArgumentException(method.getName());
                };
            }
            Target current = target;
            Class<?> resultType = method.getReturnType();
            if (current == null || Globals.currentExecution() != current.state) {
                if (resultType != void.class) throw new IllegalStateException("Synchronous proxy requires its executing Lua page");
                if (current != null) current.dispatcher.post(current.handler, method.getName(),
                        args == null ? new Object[0] : args.clone());
                return null;
            }
            LuaValue fn = current.handler.isfunction() ? current.handler : current.handler.get(method.getName());
            if (!fn.isfunction()) throw new IllegalArgumentException("Missing handler for " + method.getName());
            if (fn instanceof AsyncHandler) {
                if (resultType != void.class)
                    throw new IllegalArgumentException("Async handler cannot supply a synchronous Java result");
                current.dispatcher.post(current.handler, method.getName(), args == null ? new Object[0] : args.clone());
                return null;
            }
            LuaValue[] values = new LuaValue[args == null ? 0 : args.length];
            for (int i = 0; i < values.length; i++) values[i] = Coercion.toLua(current.state, args[i]);
            LuaValue result = LuaCall.callLua(fn, Varargs.of(values)).arg1();
            return resultType == void.class ? null : Coercion.toJava(result, resultType);
        }
    }
}
