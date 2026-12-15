package com.nekolaska.modules;

import org.luajvm.core.*;
import org.luajvm.lib.PackageLib;
import org.luajvm.vm.LuaCall;

import java.io.*;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Pattern;

/** Immutable module definitions. Loaders and package caches belong to each Lua state. */
public final class ModuleBundle {
    public interface Assets { InputStream open(String path) throws IOException; }

    private static final Pattern PATH = Pattern.compile("[A-Za-z_][A-Za-z_0-9]*(/[A-Za-z_][A-Za-z_0-9]*)*\\.lua");
    private static final int MAX_FILE = 128 * 1024;
    private static final int MAX_TOTAL = 2 * 1024 * 1024;
    private static final Pattern CLASS = Pattern.compile("Chunk_[0-9a-f]{32}_Dynamic");
    private static final int MAX_LINE = 240 + 1 + "Chunk__Dynamic".length() + 32;
    private final Map<String, Source> sources = new HashMap<>();

    private interface Loader { LuaValue bind(Globals globals); }

    private static final class Source {
        final String path;
        final Loader loader;
        Source(String path, Loader loader) { this.path = path; this.loader = loader; }
    }

    /** Call off the UI thread. Explicit paths, no filesystem fallback or classpath discovery. */
    public ModuleBundle(Assets assets, String... files) throws IOException {
        this(assets, false, files, null);
    }

    /** Only for packaged compiler outputs. Never accept downloaded or user-controlled bytecode. */
    public static ModuleBundle compiled(Assets trustedAssets, String... files) throws IOException {
        return new ModuleBundle(trustedAssets, true, files, null);
    }

    /** Compiler-owned inventory, bounded even when the last line lacks a newline. */
    public static ModuleBundle packaged(Assets trustedAssets) throws IOException {
        return packaged(trustedAssets, ModuleBundle.class.getClassLoader());
    }

    /** Only the signed application's own generated classes may supplement packaged bytecode. */
    public static ModuleBundle packaged(Assets trustedAssets, ClassLoader host) throws IOException {
        List<String> files = new ArrayList<>();
        try (Reader input = new BufferedReader(new InputStreamReader(
                trustedAssets.open("modules.list"), StandardCharsets.UTF_8.newDecoder()))) {
            StringBuilder line = new StringBuilder();
            for (int c; (c = input.read()) != -1;) {
                if (c == '\n') {
                    if (line.length() == 0 || files.size() >= 128)
                        throw new IOException("Invalid module inventory");
                    files.add(line.toString());
                    line.setLength(0);
                } else {
                    if (line.length() >= MAX_LINE) throw new IOException("Module inventory line too long");
                    line.append((char) c);
                }
            }
            if (line.length() > 0) files.add(line.toString());
        }
        ModuleBundle bundle = new ModuleBundle(trustedAssets, true, files.toArray(new String[0]), host);
        if (!bundle.sources.containsKey("main")) throw new IOException("Missing main module");
        return bundle;
    }

    private ModuleBundle(Assets assets, boolean binary, String[] files, ClassLoader host) throws IOException {
        String mode = binary ? "b" : "t";
        if (files.length > 128) throw new IOException("Too many modules");
        int remaining = MAX_TOTAL;
        byte[] buffer = new byte[4096];
        Set<String> classes = new HashSet<>();
        for (String entry : files) {
            int tab = host == null ? -1 : entry.indexOf('\t');
            String path = tab < 0 ? entry : entry.substring(0, tab);
            if (path.length() > 240 || !PATH.matcher(path).matches())
                throw new IOException("Invalid module path: " + path);
            String name = path.substring(0, path.length() - 4).replace('/', '.');
            if (name.endsWith(".init")) name = name.substring(0, name.length() - 5);
            if (sources.containsKey(name)) throw new IOException("Ambiguous module: " + name);
            if (tab >= 0) {
                String target = entry.substring(tab + 1);
                if (!CLASS.matcher(target).matches() || !classes.add(target))
                    throw new IOException("Invalid or duplicate module class: " + path);
                sources.put(name, new Source(path, generated(host, target, path)));
                continue;
            }
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (InputStream stream = assets.open(binary ? path + "c" : path)) {
                for (int n; (n = stream.read(buffer)) != -1;) {
                    remaining -= n;
                    if (remaining < 0 || bytes.size() + n > MAX_FILE)
                        throw new IOException("Source budget exceeded: " + path);
                    bytes.write(buffer, 0, n);
                }
            }
            byte[] data = bytes.toByteArray();
            if (binary) {
                if (data.length < 4 || data[0] != 27 || data[1] != 'L' || data[2] != 'u' || data[3] != 'a')
                    throw new IOException("Expected packaged Lua bytecode: " + path);
            } else {
                StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data));
            }
            sources.put(name, new Source(path, g -> g.loadBytes(data, "@" + path, mode, g).arg1()));
        }
    }

    // Resolve without running any code. PackageLib invokes this loader only on a cache miss.
    private static Loader generated(ClassLoader host, String target, String path) throws IOException {
        Method method;
        try {
            Class<?> type = Class.forName("com.nekolaska.generated." + target, false, host);
            method = type.getDeclaredMethod("run", Globals.class);
            if (!Modifier.isPublic(type.getModifiers()) || !Modifier.isPublic(method.getModifiers())
                    || !Modifier.isStatic(method.getModifiers()) || method.getReturnType() != Varargs.class)
                throw new IOException("Invalid generated module ABI: " + path);
        } catch (ReflectiveOperationException | SecurityException | LinkageError e) {
            throw new IOException("Cannot link generated module: " + path, e);
        }
        return globals -> new LuaFunction() {
            @Override public Varargs call(Varargs args) {
                try {
                    return (Varargs) method.invoke(null, globals);
                } catch (InvocationTargetException e) {
                    Throwable cause = e.getCause();
                    if (cause instanceof RuntimeException failure) throw failure;
                    if (cause instanceof Error failure) throw failure;
                    throw new LuaError("Generated module failed: " + path + ": " + cause);
                } catch (IllegalAccessException e) {
                    throw new LuaError("Cannot invoke generated module: " + path);
                }
            }
        };
    }

    /** Canonical dotted names only, with no implicit host or filesystem fallback. */
    public boolean contains(String name) { return sources.containsKey(name); }

    /** Call once on a fresh state. PackageLib owns caching, loop detection and error rollback. */
    public void install(Globals globals) {
        if (!globals.get("package").isnil()) throw new IllegalStateException("package already installed");
        LuaCall.callLua(new PackageLib(), Varargs.of(LuaValue.valueOf("package"), globals));
        LuaValue pkg = globals.get("package");
        LuaTable searchers = new LuaTable();
        searchers.set(1, new LuaFunction() {
            @Override public Varargs call(Varargs args) {
                String name = args.checkJavaString(1);
                Source source = sources.get(name);
                if (source == null) return LuaValue.valueOf("no bundled module '" + name + "'");
                LuaValue loader = source.loader.bind(globals);
                return Varargs.of(loader, LuaValue.valueOf(source.path));
            }
        });
        pkg.set("path", LuaValue.valueOf(""));
        pkg.set("searchpath", LuaValue.NIL);
        pkg.set("searchers", searchers);
    }
}
