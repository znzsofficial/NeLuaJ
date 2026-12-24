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
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.HashSet;
import java.util.HashMap;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.IdentityHashMap;
import java.util.Objects;
import java.util.Set;

/**
 * Per-page interface bridge. Install, create proxies and close only on the page's
 * serialized execution path. Only synchronous pages admit external calls on their owner thread.
 */
public final class PageJavaContext implements LuaJavaContext, AutoCloseable {
    /** A call creates a cold task. Only page-dispatched void events may start it. */
    public interface AsyncHandler {}

    @FunctionalInterface
    public interface Dispatcher {
        void post(Event event);
    }

    /** Keep the registration alive until delivery. A detached registration retains no page. */
    public static final class Event {
        private final Listener source;
        private final String method;
        private final Object[] args;
        private final LuaValue selected;
        private Event(Listener source, Method method, Object[] args) {
            this(source, method, args, null);
        }
        private Event(Listener source, Method method, Object[] args, LuaValue selected) {
            this.source = source;
            this.selected = selected;
            this.method = method.getName();
            this.args = args == null ? new Object[0] : args.clone();
        }
        public String method() { return method; }
        public Object[] arguments() { return args.clone(); }
        public String latestKey() { return source.latestKey; }
        public boolean detached() { return source.target == null; }

        /** Call only on the receiving page. Null means released before delivery. */
        public LuaValue handler(Globals owner) {
            Target target = source.target;
            if (target == null) return null;
            if (owner != target.state) throw new IllegalArgumentException("Foreign page listener");
            return selected != null ? selected : target.handler;
        }
    }

    private final ClassLoader loader;
    private Delivery delivery;
    private Globals state;
    private LuaTable roots;
    private final ReferenceQueue<Listener> collected = new ReferenceQueue<>();
    private final Set<Pin> pins = new HashSet<>();
    private final IdentityHashMap<LuaValue, Integer> counts = new IdentityHashMap<>();
    private final HashMap<String, Object> changes = new HashMap<>();
    private final HashMap<Class<?>, Object> defaults = new HashMap<>();
    private ListenerChange changing;

    /** Some void interfaces borrow their arguments for the duration of the call only. */
    public interface SynchronousCallback {}

    private static boolean borrowsArguments(Method method) {
        return SynchronousCallback.class.isAssignableFrom(method.getDeclaringClass());
    }

    private static boolean immediate(Method method) {
        return method.getReturnType() != void.class || borrowsArguments(method);
    }

    /** Register a host implementation only for stateless interface defaults.
     * Defaults dispatching back to abstract methods require a real bridge instead. */
    public <T> void registerDefaults(Class<T> type, T receiver) {
        if (state == null || !type.isInterface() || !type.isInstance(receiver))
            throw new IllegalArgumentException("Expected an installed page and interface receiver");
        defaults.put(type, receiver);
    }

    public static PageJavaContext current() {
        PageJavaContext context = executing();
        if (context != null) return context;
        throw new IllegalStateException("Expected the executing Lua page");
    }

    public boolean isSynchronous() { return delivery != null && delivery.enter != null; }

    public static PageJavaContext executing() {
        Globals state = Globals.currentExecution();
        JavaLib lib = JavaLib.forGlobals(state);
        return lib != null && lib.getLuaContext() instanceof PageJavaContext page && page.state == state ? page : null;
    }

    /** Score only. Do not create a proxy, pin a function or invoke Lua while considering overloads. */
    public boolean acceptsFunction(Class<?> type, LuaValue fn) {
        if (delivery == null) return false;
        try {
            validate(new Class<?>[]{type}, fn);
            return true;
        } catch (IllegalArgumentException | NoClassDefFoundError incompatible) {
            return false;
        }
    }

    /** Owner lane only. Each registration owns a separate proxy, even for shared closures. */
    @SuppressWarnings("unchecked")
    public <T> Consumer<T> bindLatest(String key, LuaValue handler) {
        Objects.requireNonNull(key);
        if (handler.isnil()) {
            clearLatest(key);
            return null;
        }
        if (!changes.containsKey(key) && changes.size() >= 256)
            throw new IllegalStateException("Too many change listeners");
        Consumer<T> proxy = (Consumer<T>) createProxy(new Class<?>[]{Consumer.class}, handler);
        ((Listener) Proxy.getInvocationHandler(proxy)).latestKey = key;
        Object previous = changes.put(key, proxy);
        if (previous != null) releaseProxy(previous);
        return proxy;
    }

    public void clearLatest(String key) {
        Object previous = changes.remove(key);
        if (previous != null) releaseProxy(previous);
    }

    public PageJavaContext(ClassLoader loader, Dispatcher dispatcher) {
        this(loader, new Delivery(Objects.requireNonNull(dispatcher), null, null, null));
    }

    /** The host checks lifecycle and enters the page state inline, including on reentry. */
    public static PageJavaContext synchronous(ClassLoader loader, Function<Supplier<Object>, Object> enter) {
        return synchronous(loader, enter, null);
    }

    /** Only outer void/boolean UI calls may report failures and leave the event unconsumed. */
    public static PageJavaContext synchronous(ClassLoader loader, Function<Supplier<Object>, Object> enter,
                                              Consumer<Throwable> report) {
        return synchronous(loader, enter, report, null);
    }

    /** Only a page with an owner-loop dispatcher can start asynchronous void events. */
    public static PageJavaContext synchronous(ClassLoader loader, Function<Supplier<Object>, Object> enter,
                                              Consumer<Throwable> report, Dispatcher events) {
        return new PageJavaContext(loader, new Delivery(events, Thread.currentThread(), Objects.requireNonNull(enter), report));
    }

    private record Delivery(Dispatcher dispatcher, Thread owner, Function<Supplier<Object>, Object> enter,
                            Consumer<Throwable> report) {}

    private PageJavaContext(ClassLoader loader, Delivery delivery) {
        this.loader = Objects.requireNonNull(loader);
        this.delivery = delivery;
    }

    /** Bare states gain argument conversion without exposing arbitrary class imports. */
    public void install(Globals globals) {
        if (delivery == null || state != null) throw new IllegalStateException("Page already installed or closed");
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
        validate(interfaces, handler);
        // Reclaim Lua GC roots on the owner thread, never on the JVM reference handler.
        Pin old;
        while ((old = (Pin) collected.poll()) != null) unpin(old);
        Listener listener = new Listener(new Target(state, handler, delivery,
                defaults.isEmpty() ? java.util.Collections.emptyMap() : new HashMap<>(defaults)));
        Object proxy = Proxy.newProxyInstance(loader, interfaces, listener);
        listener.pin = new Pin(listener, collected, handler);
        pins.add(listener.pin);
        counts.merge(handler, 1, Integer::sum);
        roots.rawset(handler, LuaValue.TRUE);
        return proxy;
    }

    private void validate(Class<?>[] interfaces, LuaValue handler) {
        Method single = null;
        for (Class<?> type : interfaces) {
            if (!type.isInterface()) throw new IllegalArgumentException("Expected interface: " + type.getName());
            for (Method method : type.getMethods()) {
                if (!Modifier.isAbstract(method.getModifiers())) continue;
                String name = method.getName();
                if (method.getParameterCount() == 0 && (name.equals("hashCode") || name.equals("toString")) ||
                        name.equals("equals") && Arrays.equals(method.getParameterTypes(), new Class<?>[]{Object.class}))
                    continue;
                if (handler.isfunction() && single != null && (!single.getName().equals(name) ||
                        !Arrays.equals(single.getParameterTypes(), method.getParameterTypes())))
                    throw new IllegalArgumentException("Multiple interface methods require a handler table: " + name);
                single = method;
                LuaValue fn = handler.isfunction() ? handler : handler.rawget(LuaValue.valueOf(name));
                if (!fn.isfunction()) throw new IllegalArgumentException("Missing handler for " + name);
                if (fn instanceof AsyncHandler && (immediate(method) || delivery.dispatcher == null))
                    throw new IllegalArgumentException("Async handler cannot supply a synchronous Java result: " + name);
            }
        }
        if (single == null) throw new IllegalArgumentException("Expected an abstract interface method");
    }

    /** Owner-thread operation. Disconnect only this proxy, even if another uses the same closure. */
    public boolean releaseProxy(Object proxy) {
        if (state == null || proxy == null || !Proxy.isProxyClass(proxy.getClass()) ||
                !(Proxy.getInvocationHandler(proxy) instanceof Listener listener)) return false;
        Target target = listener.target;
        if (target == null || target.state != state) return false;
        if (listener.latestKey != null) changes.remove(listener.latestKey, proxy);
        detach(listener.pin);
        return true;
    }

    private void detach(Pin pin) {
        Listener listener = pin.get();
        if (listener != null) {
            listener.target = null;
            listener.pin = null;
        }
        unpin(pin);
    }

    /** Only automatic single-slot listener setters own their proxies. Explicit java.proxy values
     * can be shared across widgets and remain owned by the caller. Never retain a widget here. */
    private Pin registration(Object widget, Method setter) {
        for (Pin pin : pins) {
            if (pin.widget != null && pin.widget.get() == widget && setter.equals(pin.setter)) return pin;
        }
        return null;
    }

    public ListenerChange listenerChange(Object widget, Method setter, Object value, boolean automatic) {
        if (this != executing()) throw new IllegalStateException("Expected the executing Lua page");
        Pin previous = registration(widget, setter);
        Pin managed = null;
        if (value != null && Proxy.isProxyClass(value.getClass()) &&
                Proxy.getInvocationHandler(value) instanceof Listener next) {
            if (previous != null && previous == next.pin && changing == null) return null;
            if (automatic && next.target != null && next.target.state == state) managed = next.pin;
        }
        if (previous == null && managed == null && changing == null) return null;
        return changing = new ListenerChange(changing, widget, setter, previous, managed);
    }

    /** A setter may synchronously replace or clear its own slot, even during its first
     * registration. Keep the widget only on the active call stack, never in the pin. */
    public final class ListenerChange {
        private final ListenerChange parent;
        private final Object widget;
        private final Method setter;
        private final Pin previous, replacement;
        private boolean superseded;

        private ListenerChange(ListenerChange parent, Object widget, Method setter, Pin previous, Pin replacement) {
            this.parent = parent;
            this.widget = widget;
            this.setter = setter;
            this.previous = previous;
            this.replacement = replacement;
        }

        public void finish(boolean installed) {
            changing = parent;
            if (state == null) return;
            if (!installed || superseded) {
                if (replacement != null) detach(replacement);
                return;
            }
            for (ListenerChange outer = parent; outer != null; outer = outer.parent) {
                if (outer.widget == widget && setter.equals(outer.setter)) outer.superseded = true;
            }
            if (previous != null) detach(previous);
            if (replacement != null && pins.contains(replacement)) {
                replacement.widget = new WeakReference<>(widget);
                replacement.setter = setter;
            }
        }
    }

    private void unpin(Pin pin) {
        if (!pins.remove(pin)) return;
        int count = counts.get(pin.handler);
        if (count == 1) {
            counts.remove(pin.handler);
            roots.rawset(pin.handler, LuaValue.NIL);
        } else counts.put(pin.handler, count - 1);
    }

    @Override public void close() {
        if (state == null) {
            delivery = null;
            return;
        }
        for (Pin pin : pins) {
            Listener listener = pin.get();
            if (listener != null) {
                listener.target = null;
                listener.pin = null;
            }
        }
        pins.clear();
        changes.clear();
        counts.clear();
        defaults.clear();
        state.registry.rawset(roots, LuaValue.NIL);
        roots = null;
        delivery = null;
        state = null;
    }

    @Override public ClassLoader getClassLoader() { return loader; }
    @Override public Object getApplication() { return null; }
    @Override public Object override(Class<?> type, Varargs args) {
        throw new UnsupportedOperationException("Only Java interfaces are supported");
    }

    private static final class Pin extends WeakReference<Listener> {
        final LuaValue handler;
        WeakReference<Object> widget;
        Method setter;
        Pin(Listener listener, ReferenceQueue<Listener> queue, LuaValue handler) {
            super(listener, queue);
            this.handler = handler;
        }
    }

    private record Target(Globals state, LuaValue handler, Delivery delivery,
                          java.util.Map<Class<?>, Object> defaults) {}

    private static final class Listener implements InvocationHandler {
        volatile Target target;
        final boolean synchronous;
        final boolean uiBoundary;
        String latestKey;
        Pin pin;

        Listener(Target target) {
            this.target = target;
            synchronous = target.delivery.enter != null;
            uiBoundary = synchronous && target.delivery.report != null;
        }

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
            if (current != null && method.isDefault()) {
                Object receiver = current.defaults.get(method.getDeclaringClass());
                if (receiver != null) {
                    try {
                        return method.invoke(receiver, args);
                    } catch (ReflectiveOperationException failure) {
                        throw new IllegalStateException("Interface default failed: " + method, failure);
                    }
                }
                throw new UnsupportedOperationException("Default interface method: " + method.getName());
            }
            if (synchronous) {
                // Android can deliver an already posted event after release. Keep no
                // reference to the reporter or its Activity just to reject this call.
                if (current == null && uiBoundary) {
                    if (method.getReturnType() == void.class) return null;
                    if (method.getReturnType() == boolean.class) return false;
                }
                if (current == null) throw new IllegalStateException("Page listener detached");
                if (Thread.currentThread() != current.delivery.owner)
                    throw new IllegalStateException("Synchronous proxy requires its owner thread");
                Globals executing = Globals.currentExecution();
                if (executing != null && executing != current.state)
                    throw new IllegalStateException("Foreign page listener");
                Supplier<Object> callback = () -> {
                    if (target != current || Globals.currentExecution() != current.state ||
                            Thread.currentThread() != current.delivery.owner)
                        throw new IllegalStateException("Synchronous proxy requires its executing Lua page");
                    return call(current, method, args);
                };
                Class<?> type = method.getReturnType();
                if (executing != null || current.delivery.report == null || (type != void.class && type != boolean.class))
                    return current.delivery.enter.apply(callback);
                try {
                    return current.delivery.enter.apply(callback);
                } catch (RuntimeException failure) {
                    current.delivery.report.accept(failure);
                    return type == boolean.class ? Boolean.FALSE : null;
                }
            }
            if (current == null || Globals.currentExecution() != current.state) {
                if (immediate(method)) throw new IllegalStateException("Synchronous proxy requires its executing Lua page");
                if (current != null) current.delivery.dispatcher.post(new Event(this, method, args));
                return null;
            }
            return call(current, method, args);
        }

        private Object call(Target current, Method method, Object[] args) {
            Class<?> resultType = method.getReturnType();
            LuaValue fn = current.handler.isfunction() ? current.handler : current.handler.get(method.getName());
            if (!fn.isfunction()) throw new IllegalArgumentException("Missing handler for " + method.getName());
            if (fn instanceof AsyncHandler) {
                if (current.delivery.dispatcher == null || immediate(method))
                    throw new IllegalArgumentException("Async handler cannot supply a synchronous Java result: " + method.getName());
                current.delivery.dispatcher.post(new Event(this, method, args, synchronous ? fn : null));
                return null;
            }
            LuaValue[] values = new LuaValue[args == null ? 0 : args.length];
            for (int i = 0; i < values.length; i++) values[i] = Coercion.toLua(current.state, args[i]);
            Varargs arguments = Varargs.of(values);
            LuaValue result = (borrowsArguments(method) ? LuaCall.callNoYield(fn, arguments)
                    : LuaCall.callLua(fn, arguments)).arg1();
            if (resultType == void.class) return null;
            if (result.isnil() && !resultType.isPrimitive()) return null;
            if (result.isnil() || Coercion.getCoercion(resultType).score(result) >= Coercion.SCORE_UNCOERCIBLE)
                throw new IllegalArgumentException("Incompatible return for " + method.getName() + ": expected " + resultType.getName());
            return Coercion.toJava(result, resultType);
        }
    }
}
