package com.nekolaska.ui;

import java.lang.reflect.Modifier;
import java.lang.reflect.Constructor;

/** Check the page policy on the Lua lane. Resolve and instantiate only on the UI lane. */
final class NativeWidget {
    private final String name;

    private NativeWidget(String name) { this.name = name; }

    static NativeWidget request(PageClasses permitted, String name) {
        if (permitted == null) throw new SecurityException("nativeView requires trustedJava");
        if (name == null || name.isEmpty() || name.length() > 256 || !permitted.allows(name))
            throw new IllegalArgumentException("Widget unavailable in " + permitted.profile.id + ": " + name);
        return new NativeWidget(name);
    }

    <T> Constructor<? extends T> constructor(ClassLoader loader, Class<T> base, Class<?> contextType, Class<?> expected) {
        return resolve(loader, base, expected, contextType);
    }

    // Only intercept exact inventory entries. The host's inflater remains responsible for
    // framework, AppCompat and Material tags, including their theme and factory handling.
    static <T,C,A> T inflate(PageClasses classes, String name, Class<T> base,
                             Class<C> contextType, C context, Class<A> attributeType, A attributes) {
        if (!classes.owns(name)) return null;
        var constructor = new NativeWidget(name).resolve(classes.loader, base, null, contextType, attributeType);
        return instantiate(constructor, context, attributes);
    }

    private <T> Constructor<? extends T> resolve(ClassLoader loader, Class<T> base, Class<?> expected,
                                                  Class<?>... parameters) {
        try {
            // Check type and constructor before running even the static initializer.
            Class<?> type = Class.forName(name, false, loader);
            if (expected != null && type != expected)
                throw new IllegalArgumentException("Widget class belongs to another loader: " + name);
            int modifiers = type.getModifiers();
            if (!base.isAssignableFrom(type) || !Modifier.isPublic(modifiers) || Modifier.isAbstract(modifiers))
                throw new IllegalArgumentException("Expected public concrete " + base.getName() + ": " + name);
            return type.asSubclass(base).getConstructor(parameters);
        } catch (ReflectiveOperationException | LinkageError failure) {
            throw new IllegalArgumentException("Cannot create widget " + name + " with "
                    + java.util.Arrays.toString(parameters), failure);
        }
    }

    <T,C> T create(ClassLoader loader, Class<T> base, Class<C> contextType, C context) {
        return instantiate(constructor(loader, base, contextType, null), context);
    }

    static <T> T instantiate(Constructor<? extends T> constructor, Object... arguments) {
        try {
            return constructor.newInstance(arguments);
        } catch (ReflectiveOperationException | LinkageError failure) {
            throw new IllegalArgumentException("Cannot create widget " + constructor.getName(), failure);
        }
    }
}
