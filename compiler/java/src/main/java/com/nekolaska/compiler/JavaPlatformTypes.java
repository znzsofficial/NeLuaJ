package com.nekolaska.compiler;

import com.nekolaska.config.ProjectClasses;
import com.nekolaska.config.ProjectLibraries;
import org.eclipse.jdt.internal.compiler.classfmt.ClassFileReader;
import org.eclipse.jdt.internal.compiler.classfmt.ClassFormatException;
import org.eclipse.jdt.internal.compiler.env.INameEnvironment;
import org.eclipse.jdt.internal.compiler.env.NameEnvironmentAnswer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.zip.ZipInputStream;

/** Shared IDE types plus a private, frozen classpath for exactly one ECJ compilation. */
final class JavaPlatformTypes implements INameEnvironment {
    private static final Archive PLATFORM = new Archive(
            () -> JavaPlatformTypes.class.getResourceAsStream("/nelua-platform.zip"));
    /** Read-only platform data. Each compilation still owns its readers and dependency overlay. */
    interface Source {
        boolean contains(String key);
        boolean isPackage(String path);
        byte[] read(String key) throws IOException;
    }

    private final Source platform;
    private final Index libraries;
    private final BooleanSupplier cancelled;

    private JavaPlatformTypes(Source platform, Index libraries, BooleanSupplier cancelled) {
        this.platform = platform;
        this.libraries = libraries;
        this.cancelled = cancelled;
    }

    static JavaPlatformTypes open(BooleanSupplier cancelled) throws IOException {
        return PLATFORM.open(cancelled);
    }

    static JavaPlatformTypes open(Map<String, byte[]> dependencies, BooleanSupplier cancelled) throws IOException {
        return open(dependencies, cancelled, null);
    }

    static JavaPlatformTypes open(Map<String, byte[]> dependencies, BooleanSupplier cancelled, Source source) throws IOException {
        ProjectJavaCompiler.check(cancelled);
        if (dependencies.size() > ProjectClasses.MAX_CLASSES) throw new IOException("依赖类数量超限");
        var defaults = source == null ? open(cancelled) : new JavaPlatformTypes(source, null, cancelled);
        if (dependencies.isEmpty()) return defaults;
        // No dependency bytes, readers or package names can enter the shared Archive.
        var types = new HashMap<String, byte[]>();
        var packages = new HashSet<String>();
        int remaining = ProjectLibraries.MAX_TOTAL_CLASSES;
        for (var entry : dependencies.entrySet()) {
            ProjectJavaCompiler.check(cancelled);
            String name = entry.getKey();
            byte[] input = entry.getValue();
            if (!ProjectClasses.accepts(name)) throw new IOException("无效或保留的依赖类名");
            if (input == null || input.length > ProjectLibraries.MAX_CLASS_BYTES || input.length > remaining)
                throw new IOException("依赖类大小超限 " + name);
            remaining -= input.length;
            String path = name.replace('.', '/') + ".class";
            byte[] frozen = input.clone();
            ProjectLibraries.validateClass(name, frozen);
            if (defaults.platform.contains(path) || types.putIfAbsent(path, frozen) != null)
                throw new IOException("重复或平台冲突类 " + name);
            addPackages(packages, path);
        }
        return new JavaPlatformTypes(defaults.platform, new Index(types, packages), cancelled);
    }

    // Only the immutable IDE archive lives across compilations. The supplier never
    // captures a project, ECJ session, or cancellation token.
    static final class Archive {
        private final Supplier<InputStream> resource;
        private Index ready;

        Archive(Supplier<InputStream> resource) { this.resource = resource; }

        synchronized JavaPlatformTypes open(BooleanSupplier cancelled) throws IOException {
            ProjectJavaCompiler.check(cancelled);
            if (ready == null) {
                Index loaded = load(resource.get(), cancelled);
                ProjectJavaCompiler.check(cancelled);
                ready = loaded;
            }
            return new JavaPlatformTypes(ready, null, cancelled);
        }
    }

    private record Index(Map<String, byte[]> types, Set<String> packages) implements Source {
        public boolean contains(String key) { return types.containsKey(key); }
        public boolean isPackage(String path) { return packages.contains(path); }
        public byte[] read(String key) { return types.get(key); }
    }

    private static Index load(InputStream resource, BooleanSupplier cancelled) throws IOException {
        if (resource == null) throw new IOException("IDE 缺少 Java 平台类型");
        var types = new HashMap<String, byte[]>();
        var packages = new HashSet<String>();
        // The static index only contains IDE signatures. Never consult a writable
        // SDK copy or the desktop/Android class loader for types.
        try (var zip = new ZipInputStream(resource)) {
            int remaining = 2 * 1024 * 1024;
            var buffer = new byte[4096];
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                ProjectJavaCompiler.check(cancelled);
                String path = entry.getName();
                if (!path.endsWith(".class") || types.size() >= 4096 || types.containsKey(path))
                    throw new IOException("无效的 Java 平台类型清单");
                var bytes = new ByteArrayOutputStream();
                for (int n; (n = zip.read(buffer)) != -1;) {
                    ProjectJavaCompiler.check(cancelled);
                    if ((remaining -= n) < 0) throw new IOException("Java 平台类型超限");
                    bytes.write(buffer, 0, n);
                }
                types.put(path, bytes.toByteArray());
                addPackages(packages, path);
            }
        }
        if (!types.containsKey("java/lang/Object.class")) throw new IOException("缺少 Java 平台类型");
        return new Index(Collections.unmodifiableMap(types), Collections.unmodifiableSet(packages));
    }

    static void addPackages(Set<String> packages, String path) {
        for (int i = path.lastIndexOf('/'); i > 0; i = path.lastIndexOf('/', i - 1)) {
            if (!packages.add(path.substring(0, i))) break;
        }
    }

    boolean contains(String name) {
        String key = name + ".class";
        return platform.contains(key) || libraries != null && libraries.contains(key);
    }

    private static String prefix(char[][] parts) {
        var s = new StringBuilder();
        if (parts != null) for (var part : parts) s.append(part).append('/');
        return s.toString();
    }

    @Override public boolean isPackage(char[][] parent, char[] name) {
        ProjectJavaCompiler.check(cancelled);
        String path = prefix(parent) + new String(name);
        return platform.isPackage(path) || libraries != null && libraries.isPackage(path);
    }

    @Override public NameEnvironmentAnswer findType(char[][] parts) {
        String path = prefix(parts);
        return path.isEmpty() ? null : read(path.substring(0, path.length() - 1));
    }

    @Override public NameEnvironmentAnswer findType(char[] name, char[][] parent) {
        return read(prefix(parent) + new String(name));
    }

    private NameEnvironmentAnswer read(String path) {
        ProjectJavaCompiler.check(cancelled);
        String key = path + ".class";
        byte[] bytes;
        try { bytes = platform.read(key); }
        catch (IOException e) { throw new UncheckedIOException("读取 Java 平台类型失败 " + key, e); }
        boolean external = bytes == null;
        if (external && libraries != null) bytes = libraries.read(key);
        if (bytes == null) return null;
        try {
            // ECJ lazily resolves and resets readers. Keep their byte arrays session-local.
            // Eagerly validate the selected external class here, before it enters
            // ECJ resolution. Keep the fast lazy path for trusted platform stubs.
            var reader = new ClassFileReader(bytes.clone(), key.toCharArray(), external);
            if (!path.equals(new String(reader.getName()))) throw new IOException("Java 类名不匹配 " + key);
            return new NameEnvironmentAnswer(reader, null);
        } catch (ClassFormatException | RuntimeException | IOException error) {
            throw new UncheckedIOException(new IOException("读取 Java 类型失败 " + key, error));
        }
    }

    @Override public void cleanup() {} // No streams or compiler-owned state in the archive.
}
