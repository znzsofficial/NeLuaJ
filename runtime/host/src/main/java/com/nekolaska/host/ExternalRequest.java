package com.nekolaska.host;

import org.luajvm.bind.Coercion;
import org.luajvm.bind.JavaObject;
import org.luajvm.core.*;

import java.lang.ref.WeakReference;
import java.util.Objects;
import java.util.function.UnaryOperator;

/** One per native page. The weak reference itself serves as the page's unique token. */
public final class ExternalRequest<T> {
    private final Class<T> type;
    private final UnaryOperator<T> copy;
    private volatile WeakReference<Globals> owner;

    public ExternalRequest(Class<T> type, UnaryOperator<T> copy) {
        this.type = Objects.requireNonNull(type);
        this.copy = Objects.requireNonNull(copy);
    }

    private record Payload(WeakReference<Globals> owner, Object value) {}

    public void install(Globals g) {
        if (owner != null) throw new IllegalStateException("page.external already installed");
        var page = g.get("page").checktable();
        owner = new WeakReference<>(g);
        page.set("external", new LuaFunction() {
            @Override public Varargs call(Varargs args) {
                if (args.narg() != 1 || !(args.arg1() instanceof JavaObject object)
                        || !type.isInstance(object.touserdata()))
                    throw new LuaError("page.external expects one " + type.getName() + " instance");
                T snapshot = copy.apply(type.cast(object.touserdata()));
                return LuaAsync.request(RequestBatch.single("page.external", new Object[]{new Payload(owner, snapshot)}));
            }
        });
    }

    public T payload(Object[] args) {
        if (args == null || args.length != 1 || !(args[0] instanceof Payload payload)
                || payload.owner != owner) return null;
        return type.cast(payload.value);
    }

    public Object result(T value) {
        if (owner == null) throw new IllegalStateException("page.external is not installed");
        return value == null ? null : new Result(owner, type.cast(value));
    }

    static final class Result {
        private final WeakReference<Globals> owner;
        private final Object value;

        private Result(WeakReference<Globals> owner, Object value) {
            this.owner = owner;
            this.value = value;
        }

        LuaValue decode(Globals g) {
            if (g == null || owner.get() != g) throw new IllegalArgumentException("Foreign page.external result");
            return Coercion.toLua(g, value);
        }
    }
}
