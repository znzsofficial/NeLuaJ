package com.nekolaska.modules;

import com.nekolaska.host.LuaPage;
import com.nekolaska.host.OwnerLuaPage;
import com.nekolaska.host.LuaTaskHost;
import com.nekolaska.runtime.PageJavaContext;
import org.luajvm.core.Globals;

import java.util.Objects;
import java.util.function.Consumer;

/**
 * Application-scoped factory. No Lua heap, executor or Activity is retained here.
 * Each page and worker pool belongs to its caller, who must close it.
 */
public final class LuaRuntime {
    private final ModuleBundle modules;
    private final ClassLoader loader;

    public LuaRuntime(ModuleBundle modules, ClassLoader loader) {
        this.modules = Objects.requireNonNull(modules);
        this.loader = Objects.requireNonNull(loader);
    }

    public LuaPage newPage(int active, int queued, Consumer<Throwable> errors,
                           Consumer<Globals> configure, LuaTaskHost.Requests requests) {
        return newPage(active, queued, errors, configure, requests, null);
    }

    public LuaPage newPage(int active, int queued, Consumer<Throwable> errors,
                           Consumer<Globals> configure, LuaTaskHost.Requests requests,
                           LuaPage.RequestExtension extension) {
        return new Binding(active, queued, errors, Objects.requireNonNull(configure), requests, extension).page;
    }

    /** UI code and each resumable event segment run on the page owner. */
    public OwnerLuaPage newSynchronousPage(Consumer<Throwable> errors, Consumer<Globals> configure) {
        Objects.requireNonNull(errors);
        Objects.requireNonNull(configure);
        class OwnerBinding {
            PageJavaContext context;
            final OwnerLuaPage page = new OwnerLuaPage(this::install, this::release);

            void install(Globals g) {
                modules.install(g);
                context = page.javaContext(loader, errors);
                context.install(g);
                configure.accept(g);
            }

            void release() {
                if (context != null) context.close();
            }
        }
        return new OwnerBinding().page;
    }

    /** Independent jobs share immutable bundle bytes only. No page heap, Java proxies or UI. */
    public LuaTaskHost newWorkers(int active, int queued, Consumer<Throwable> errors) {
        return new LuaTaskHost(active, queued, errors, modules);
    }

    private final class Binding {
        final LuaPage page;
        PageJavaContext context;

        Binding(int active, int queued, Consumer<Throwable> errors,
                Consumer<Globals> configure, LuaTaskHost.Requests requests, LuaPage.RequestExtension extension) {
            // Setup runs lazily on the first page job, after construction.
            page = new LuaPage(active, queued, errors, g -> {
                modules.install(g);
                context = new PageJavaContext(loader, page()::post);
                context.install(g);
                configure.accept(g);
            }, requests, this::release, extension);
        }

        private LuaPage page() { return page; }

        private void release() {
            if (context != null) context.close();
        }
    }
}
