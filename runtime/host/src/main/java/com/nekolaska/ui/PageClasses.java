package com.nekolaska.ui;

import com.nekolaska.config.ProjectClasses;
import com.nekolaska.layout.RuntimeProfile;
import com.nekolaska.modules.ModuleBundle;
import org.luajvm.bind.JavaLib;
import org.luajvm.bind.TrustedJava;
import org.luajvm.core.Globals;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.util.Collections;
import java.util.Set;

/** One compilation's exact imports. Never share a loader or append names across reruns. */
final class PageClasses {
    final RuntimeProfile profile;
    final ClassLoader loader;
    private final Set<String> names;

    private PageClasses(RuntimeProfile profile, ClassLoader loader, Set<String> names) {
        this.profile = profile;
        this.loader = loader;
        this.names = names;
    }

    static PageClasses platform(RuntimeProfile profile, ClassLoader loader) {
        return new PageClasses(profile, loader, Collections.emptySet());
    }

    static PageClasses compiled(RuntimeProfile profile, ClassLoader loader, ModuleBundle.Assets assets,
                                boolean trusted) throws IOException {
        InputStream source;
        try { source = assets.open(ProjectClasses.ASSET); }
        catch (FileNotFoundException absent) {
            return platform(profile, loader != null ? loader : PageClasses.class.getClassLoader());
        }
        try (InputStream stream = source) {
            if (!trusted) throw new IOException("工程 Java 类需要 trustedJava");
            if (loader == null) throw new IOException("工程 Java 类缺少 DEX 加载器");
            Set<String> names = ProjectClasses.read(stream);
            for (String name : names) {
                try {
                    // Reject a parent-first collision before bindClassForName can initialize it.
                    if (Class.forName(name, false, loader).getClassLoader() != loader)
                        throw new IOException("工程 Java 类与宿主冲突: " + name);
                } catch (ClassNotFoundException | LinkageError failure) {
                    throw new IOException("工程 Java 类无法加载: " + name, failure);
                }
            }
            // D8 helpers must resolve in this loader but are never Lua import targets.
            var imports = new java.util.HashSet<>(names);
            imports.removeIf(name -> !ProjectClasses.accepts(name));
            return new PageClasses(profile, loader, Collections.unmodifiableSet(imports));
        }
    }

    boolean allows(String name) {
        return profile.allowsClass(name) || names.contains(name);
    }

    boolean owns(String name) { return names.contains(name); }

    void install(Globals globals) {
        // PageJavaContext uses its loader for proxies. Class imports consult JavaLib separately.
        if (!names.isEmpty())
            JavaLib.forGlobals(globals).publishClassLoaders(Collections.singletonList(loader));
        TrustedJava.install(globals, this::allows);
    }
}
