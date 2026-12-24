package com.nekolaska.ui;

import com.nekolaska.layout.LayoutClass;
import com.nekolaska.layout.LayoutSpec;
import com.nekolaska.runtime.PageJavaContext;
import com.nekolaska.rules.JavaSetterRules;
import org.luajvm.bind.Coercion;
import org.luajvm.bind.JavaClass;
import org.luajvm.bind.JavaObject;
import org.luajvm.core.Globals;
import org.luajvm.core.LuaFunction;
import org.luajvm.core.LuaValue;

import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.function.BiFunction;

/**
 * One synchronous loadlayout transaction. The detached layout only contains class names
 * and event indices. Constructors, views and handlers stay here until publication.
 */
final class NativeLayout<T,C> implements BiFunction<LayoutSpec.Node,C,T> {
    private final PageClasses permitted;
    private final Class<T> base;
    private final Class<C> context;
    private final Globals owner;
    private final Map<String, Constructor<? extends T>> constructors = new HashMap<>();
    private final ArrayList<LuaFunction> handlers = new ArrayList<>();
    private record Setter(JavaObject object, String method, LuaValue value) {}
    private final ArrayList<Setter> properties = new ArrayList<>();
    private final ArrayList<Setter> listeners = new ArrayList<>();
    private int installed;

    NativeLayout(PageClasses permitted, Class<T> base, Class<C> context, Globals owner) {
        this.permitted = permitted;
        this.base = base;
        this.context = context;
        this.owner = owner;
    }

    LayoutClass describe(Class<?> type) {
        String name = type.getName();
        var previous = constructors.get(name);
        if (previous == null) {
            var request = NativeWidget.request(permitted, name);
            constructors.put(name, request.constructor(permitted.loader, base, context, type));
        } else if (previous.getDeclaringClass() != type) {
            throw new IllegalArgumentException("Conflicting widget class: " + name);
        }
        for (Class<?> parent = type; parent != null; parent = parent.getSuperclass()) {
            LayoutClass widget = LayoutClass.resolve(parent.getName());
            if (widget != null) return parent == type ? widget : widget.subclass(name);
        }
        throw new IllegalArgumentException("Unsupported widget hierarchy: " + name);
    }

    LayoutClass.Event event(LuaFunction handler) {
        handlers.add(handler);
        return new LayoutClass.Event(handlers.size() - 1);
    }

    @Override public T apply(LayoutSpec.Node node, C parent) {
        var constructor = constructors.get(node.widget.name);
        if (constructor == null) throw new IllegalArgumentException("Unverified widget: " + node.widget.name);
        T view = NativeWidget.instantiate(constructor, parent);
        if (node.extras.isEmpty()) return view;
        var object = (JavaObject) Coercion.toLua(owner, view);
        var type = (JavaClass) Coercion.toLua(owner, view.getClass());
        node.extras.forEach((name, value) -> {
            boolean event = value instanceof LayoutClass.Event;
            String method = event ? JavaSetterRules.listenerName(name) : JavaSetterRules.setterName(name);
            // JavaObject.set also permits arbitrary Lua-side fields. A misspelt layout
            // attribute must instead fail rather than silently creating one of those.
            if (method == null || type.getMethod(LuaValue.valueOf(method)) == null)
                throw new IllegalArgumentException("Missing " + node.widget.name + "." + method);
            LuaValue argument = event ? handlers.get(((LayoutClass.Event) value).index()) : Coercion.toLua(owner, value);
            (event ? listeners : properties).add(new Setter(object, method, argument));
        });
        return view;
    }

    /** Install listeners after the complete tree and initial values, so initialization
     * cannot deliver a checked/text-change event to a partially mounted page. */
    void bind() {
        if (!listeners.isEmpty() && !PageJavaContext.current().isSynchronous())
            throw new IllegalStateException("Layout events require a synchronous page");
        for (var item : properties) item.object.invokeJavaMethod(item.method, item.value);
        for (var item : listeners) {
            item.object.invokeJavaMethod(item.method, item.value);
            installed++;
        }
    }

    void rollback(Throwable failure) {
        while (installed > 0) {
            var item = listeners.get(--installed);
            try { item.object.invokeJavaMethod(item.method, LuaValue.NIL); }
            catch (RuntimeException | LinkageError problem) { failure.addSuppressed(problem); }
        }
    }
}
