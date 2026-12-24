package com.nekolaska.ui;

import android.app.Application;
import com.nekolaska.modules.LuaRuntime;
import com.nekolaska.modules.ModuleBundle;
import com.nekolaska.config.ProjectConfig;
import com.nekolaska.layout.RuntimeProfile;
import com.nekolaska.host.PageOutput;

import java.io.*;
import java.util.*;

/** One immutable application image. A Runner session never replaces another page's modules. */
final class LuaProject {
    final LuaRuntime runtime;
    final PageClasses classes;
    final Map<String,String> pages, endpoints;
    final boolean trustedJava;
    final boolean synchronousUi;
    final WindowPadding.EdgePolicy edgePolicy;
    final String appName;
    final String orientation;
    final RuntimeProfile profile;
    final Set<String> permissions;
    final String session;
    final RunStorage storage;
    final ProjectText text;
    final PageOutput output;
    final PageController.NativeResources nativeResources;
    final com.nekolaska.layout.LayoutImages.Cache imageCache = new com.nekolaska.layout.LayoutImages.Cache();
    final com.nekolaska.layout.ResourceCatalog resources;

    static LuaProject packaged(Application app) throws Exception {
        ModuleBundle.Assets assets = app.getAssets()::open;
        return new LuaProject(app, ModuleBundle.packaged(assets), assets, null, null, null);
    }

    static LuaProject editor(Application app, PageController.EditorSnapshot snapshot, String storageScope,
                             PageController.ResourceFactory factory) throws Exception {
        Map<String,byte[]> resources = new HashMap<>(), sources = new HashMap<>();
        for (Map.Entry<String,byte[]> entry : snapshot.files.entrySet()) {
            String path = entry.getKey();
            if (path.startsWith("assets/")) resources.put(path.substring(7), entry.getValue());
            else if (snapshot.compiled) throw new IOException("Unexpected compiled project entry: " + path);
            else if (path.endsWith(".lua")) sources.put(path, entry.getValue());
            else if (path.equals("nelua.json")) resources.put(path, entry.getValue());
        }
        ModuleBundle.Assets assets = path -> {
            byte[] raw = resources.get(path);
            if (raw == null) throw new FileNotFoundException(path);
            return new ByteArrayInputStream(raw);
        };
        ModuleBundle bundle;
        if (snapshot.compiled) {
            // Only the locally compiled session can supply a generated class loader.
            bundle = ModuleBundle.packaged(assets, snapshot.generated);
            // ModuleBundle now owns the bytecode. Keep only resources for subsequent pages.
            resources.keySet().removeIf(path -> path.equals("modules.list") || path.endsWith(".luac"));
        } else {
            bundle = new ModuleBundle(path -> new ByteArrayInputStream(sources.get(path)),
                    sources.keySet().toArray(new String[0]));
        }
        return new LuaProject(app, bundle, assets, snapshot, storageScope, factory);
    }

    private LuaProject(Application app, ModuleBundle modules, ModuleBundle.Assets assets,
                       PageController.EditorSnapshot snapshot, String storageScope, PageController.ResourceFactory factory)
            throws Exception {
        output = snapshot == null ? null : snapshot.output;
        text = new ProjectText(assets);
        resources = text.resources();
        ProjectConfig config;
        try { config = ProjectConfig.parse(text.configuration()); }
        catch (FileNotFoundException absent) { config = null; }
        // The package installer enforces this for exports. Embedded projects bypass it.
        if (snapshot != null && config != null && config.minSdk > android.os.Build.VERSION.SDK_INT)
            throw new IOException("nelua.json 的 minSdk 要求 API " + config.minSdk
                    + "，当前设备为 API " + android.os.Build.VERSION.SDK_INT);
        pages = config == null ? Collections.emptyMap() : config.pages;
        endpoints = config == null ? Collections.emptyMap() : config.endpoints;
        trustedJava = config != null && config.trustedJava;
        synchronousUi = config != null && config.experimentalSyncUi;
        edgePolicy = new WindowPadding.EdgePolicy(config != null && config.edgeToEdge,
                snapshot != null && config != null ? config.targetSdk : 0);
        appName = config == null ? null : config.appName;
        orientation = config == null ? "system" : config.orientation;
        profile = config == null ? RuntimeProfile.LITE : config.runtime;
        permissions = config == null ? Collections.emptySet() : config.permissions;
        session = snapshot == null ? null : UUID.randomUUID().toString();
        String id = config == null ? "default" : config.packageName;
        storage = snapshot == null ? null : new RunStorage(storageScope, id);
        // Only the local compiler can supply this session's loader. Keep it off the
        // application and thread context so re-running a project cannot reuse old classes.
        classes = snapshot != null && !snapshot.compiled
                ? PageClasses.platform(profile, app.getClassLoader())
                : PageClasses.compiled(profile, snapshot == null ? app.getClassLoader() : snapshot.generated,
                        assets, trustedJava);
        runtime = new LuaRuntime(modules, classes.loader);
        if (snapshot != null && snapshot.resourceApk != null) {
            if (factory == null) throw new IOException("当前宿主无法加载工程 Android 资源");
            nativeResources = factory.open(snapshot.resourceApk);
        } else nativeResources = null;
    }

    void releaseResources() {
        if (nativeResources != null) nativeResources.close();
    }
}
