package com.nekolaska.compiler;

import com.nekolaska.language.PhoneBundle;
import com.nekolaska.language.AotProbe;
import com.nekolaska.language.RunSnapshot;
import com.nekolaska.config.ProjectClasses;
import com.nekolaska.config.ProjectLibraries;
import com.nekolaska.config.AarManifest;
import com.nekolaska.config.ModuleSelection;
import com.nekolaska.layout.ResourceArchive;
import com.nekolaska.rules.DrawViewContract;
import java.io.*;
import java.nio.channels.*;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/** Compile a local source snapshot. Never accepts a prebuilt DEX. */
public final class PhoneBuild {
    private PhoneBuild() {}
    public record Image(Map<String,byte[]> assets, byte[] dex, String codeSha256, String report,
                        String resourceSummary, AndroidInput android, Metrics metrics) {}

    /** Numeric counterpart of BuildReport. Never retain compiled inputs or a second asset map. */
    public record Metrics(int compiled, int reused, long lookupNs, long bindNs, long emitNs, long luaNs,
                          int whole, int partial, int extracted, long javaNs, long d8Ns, boolean d8Reused,
                          long resourceCheckNs) {}

    /** IDs belong to a particular linked package, never to a previous build or a different host. */
    public record Symbols(Map<String,Map<String,Integer>> ids, Map<String,int[]> styleables, byte[] preview) {}
    public record AndroidInput(Map<String,byte[]> files, AarManifest manifest, byte[] preview,
                               Map<String,byte[]> nativeLibraries) {}
    @FunctionalInterface public interface ResourceLinker {
        Symbols link(Map<String,byte[]> files) throws Exception;
    }

    /** Same backend selection for the IDE's confirmation screen, runner and APK export. */
    public static boolean hasD8() { return MixedPack.AVAILABLE; }

    public static ModuleSelection.Mode effectiveMode(ModuleSelection selection) {
        return selection.automatic() && !hasD8() ? ModuleSelection.Mode.VM : selection.mode;
    }

    public static Image compile(File privateDir, Map<String,byte[]> sources,
                                ModuleSelection selection, BooleanSupplier cancelled) throws Exception {
        return compile(privateDir, sources, selection, false, cancelled);
    }

    public static Image compile(File privateDir, Map<String,byte[]> sources,
                                ModuleSelection selection, boolean trustedJava, BooleanSupplier cancelled) throws Exception {
        return compile(privateDir, sources, selection, trustedJava, cancelled, null, null, null, false);
    }

    public static Image compileLinked(File privateDir, Map<String,byte[]> sources, ModuleSelection selection,
                                      boolean trustedJava, BooleanSupplier cancelled, String packageName,
                                      ResourceLinker linker) throws Exception {
        return compile(privateDir, sources, selection, trustedJava, cancelled, null, packageName,
                Objects.requireNonNull(linker), false);
    }

    /** Only standalone APKs have a private native library directory selected by PackageManager. */
    public static Image compileExport(File privateDir, Map<String,byte[]> sources, ModuleSelection selection,
                                      boolean trustedJava, BooleanSupplier cancelled, String packageName,
                                      ResourceLinker linker) throws Exception {
        return compile(privateDir, sources, selection, trustedJava, cancelled, null, packageName,
                Objects.requireNonNull(linker), true);
    }

    /** Isolated Lua-only ART comparison. No project flag can force a placement. */
    public static Image compileComparison(File privateDir, Map<String,byte[]> sources,
                                          String mode, BooleanSupplier cancelled) throws Exception {
        check(cancelled);
        if (!hasD8()) throw new IOException("AOT comparison requires D8");
        return compile(privateDir, sources, ModuleSelection.forPage(false, false, List.of()), false,
                cancelled, new AotProbe(mode), null, null, false);
    }

    private static Image compile(File privateDir, Map<String,byte[]> sources, ModuleSelection selection,
                                 boolean trustedJava, BooleanSupplier cancelled, AotProbe probe,
                                 String packageName, ResourceLinker linker, boolean exporting) throws Exception {
        check(cancelled);
        var lua = new LinkedHashMap<String,byte[]>();
        var javaSources = new TreeMap<String,byte[]>();
        var archives = new TreeMap<String,byte[]>();
        var resources = new TreeMap<String,byte[]>();
        for (var entry : sources.entrySet()) {
            String path = entry.getKey();
            if (path == null || ("assets/" + ProjectClasses.ASSET).equalsIgnoreCase(path))
                throw new IOException("非法或保留的工程路径");
            if (RunSnapshot.androidResource(path)) resources.put(path, entry.getValue());
            else if (RunSnapshot.library(path)) archives.put(path, entry.getValue());
            else (RunSnapshot.javaSource(path) ? javaSources : lua).put(path, entry.getValue());
        }
        if ((!archives.isEmpty() || !javaSources.isEmpty()) && !trustedJava)
            throw new IOException("Java 源码和本地依赖仅限可信工程，请检查 trustedJava");
        // Revalidate on the receiving side. The IDE has already merged resources before freezing.
        var libraries = ProjectLibraries.read(archives, cancelled);
        if (!exporting && !libraries.nativeLibraries().isEmpty())
            throw new IOException("工程含 JNI 原生库。内置运行不加载 .so，请打包后在匹配 ABI 的设备上安装。");
        var dependencies = new TreeMap<>(libraries.classes());
        String drawView = null;
        byte[] entrySource = lua.get("main.lua");
        if (entrySource != null && entrySource.length != 0 && (entrySource[0] == '-' || entrySource[0] == (byte) 0xef)) {
            try {
                drawView = DrawViewContract.declaration(new String(entrySource, java.nio.charset.StandardCharsets.UTF_8),
                        trustedJava, selection.owner);
            } catch (IllegalArgumentException invalid) {
                throw new IOException("main.lua:1: " + invalid.getMessage(), invalid);
            }
            if (drawView != null) {
                if (dependencies.containsKey(drawView) || javaSources.containsKey("java/" + drawView.replace('.', '/') + ".java"))
                    throw new IOException("main.lua:1: 自定义 View 与工程类重名 " + drawView);
                check(cancelled);
                dependencies.put(drawView, DrawViewEmitter.emit(drawView));
            }
        }
        for (var file : libraries.androidResources().entrySet()) {
            if (!RunSnapshot.androidResource(file.getKey()) || resources.putIfAbsent(file.getKey(), file.getValue()) != null)
                throw new IOException("Android 资源无效或重名：" + file.getKey());
        }
        long total = 0;
        for (byte[] bytes : resources.values()) {
            if (resources.size() > RunSnapshot.ANDROID_RESOURCES || bytes.length > RunSnapshot.ANDROID_RESOURCE_LIMIT ||
                    (total += bytes.length) > RunSnapshot.ANDROID_RESOURCE_TOTAL)
                throw new IOException("合并 Android 资源后超过数量或大小限制");
        }
        var files = Collections.unmodifiableMap(resources);
        check(cancelled);
        var symbols = linker == null ? null : linker.link(files);
        check(cancelled);
        Map<String,byte[]> generated = Collections.emptyMap();
        if (symbols != null && !symbols.ids().isEmpty() && trustedJava && hasD8()) {
            var packages = new TreeSet<>(libraries.resourcePackages());
            if (packageName != null && ProjectClasses.accepts(packageName + ".R")) packages.add(packageName);
            if (!packages.isEmpty()) generated = ResourceClasses.generate(packages, symbols.ids(), symbols.styleables());
        }
        libraries.verifyResources(generated);
        for (var type : generated.entrySet()) {
            if (dependencies.putIfAbsent(type.getKey(), type.getValue()) != null)
                throw new IOException("生成 R 类与依赖重名 " + type.getKey());
        }
        var android = new AndroidInput(files, libraries.manifest(), symbols == null ? null : symbols.preview(),
                libraries.nativeLibraries());
        for (var notice : libraries.notices().entrySet()) {
            if (lua.putIfAbsent(notice.getKey(), notice.getValue()) != null)
                throw new IOException("本地库许可文件路径已被占用：" + notice.getKey());
        }
        boolean java = !javaSources.isEmpty() || !dependencies.isEmpty();
        if (java && !hasD8()) throw new IOException("编译 Java 源码和本地类库需要 D8");
        var paths = selection.paths;
        boolean automatic = selection.automatic();
        boolean owner = selection.mode == ModuleSelection.Mode.OWNER_AUTO;
        if (!java && effectiveMode(selection) == ModuleSelection.Mode.VM) {
            var vm = PhoneBundle.compileVm(lua, cancelled);
            String details = BuildReport.vm(vm);
            return image(vm.assets(), null, automatic ? "全 VM（此 IDE 未内置 D8）" : "全 VM", details, android, cancelled, vm, 0, null);
        }
        // The runner and packager live in different processes. Keep the inode stable.
        try (var file = new RandomAccessFile(new File(privateDir, "nelua-d8.lock"), "rw");
             var lock = file.getChannel().tryLock()) {
            if (lock == null) throw busy();
            var plan = new LinkedHashMap<String,String>();
            var result = MixedPack.compile(lua, paths, cancelled, automatic ? plan::put : null, owner,
                    !java ? null : stop -> projectClasses(javaSources, dependencies, stop), probe);
            check(cancelled);
            int whole = automatic ? Collections.frequency(plan.values(), null) : paths.size();
            boolean expected = java || whole > 0 || result.lua().partialModules() > 0;
            if (expected != (result.dex() != null) || expected && result.dex().length == 0)
                throw new IOException("模块计划与生成的 DEX 不一致");
            var title = owner ? "原生页面有界自动编译" : automatic ? "自动编译" : paths.isEmpty() ? "Lua 全 VM" : "指定编译";
            var report = new StringBuilder();
            if (probe == null) BuildReport.mixed(report, result, whole, automatic, java);
            if (drawView != null) report.append("\n自定义 View  ").append(drawView);
            if (automatic) plan.forEach((path, reason) -> report.append("\n")
                    .append(reason == null ? "DEX  " : "VM  ").append(path)
                    .append(reason == null ? "" : "\n  " + reason));
            else for (String path : paths) report.append("\nDEX  ").append(path);
            if (probe != null) report.append(probe.report());
            if (!java) return image(result.assets(), result.dex(), title, report, android, cancelled, result.lua(), whole, result);
            var assets = new LinkedHashMap<>(result.assets());
            var names = result.projectDescriptors();
            assets.put("assets/" + ProjectClasses.ASSET, ProjectClasses.encode(names));
            for (String path : javaSources.keySet()) report.append("\nJava  ").append(path);
            for (String path : archives.keySet()) report.append("\n依赖  ").append(path);
            return image(Collections.unmodifiableMap(assets), result.dex(), title + "（Java 类 " + names.size() + " 个）", report, android, cancelled, result.lua(), whole, result);
        } catch (OverlappingFileLockException conflict) {
            throw busy();
        } catch (LinkageError e) {
            throw new IOException("设备无法加载 JVM 混合编译器：" + e, e);
        }
    }

    /** Libraries enter the same D8 input, digest, class inventory and limits as Java source. */
    private static Map<String,byte[]> projectClasses(Map<String,byte[]> sources, Map<String,byte[]> dependencies,
                                                      BooleanSupplier cancelled) throws IOException {
        var classes = new TreeMap<String,byte[]>();
        if (dependencies.size() > ProjectClasses.MAX_CLASSES)
            throw new IOException("Java 依赖（含 R）" + dependencies.size() + " 个，超过加载清单上限 "
                    + ProjectClasses.MAX_CLASSES + " 个");
        if (!sources.isEmpty()) classes.putAll(ProjectJavaCompiler.compile(sources, dependencies, cancelled));
        for (var entry : dependencies.entrySet()) {
            check(cancelled);
            String descriptor = "L" + entry.getKey().replace('.', '/') + ";";
            if (classes.putIfAbsent(descriptor, entry.getValue()) != null)
                throw new IOException("Java 源码与依赖类重名 " + entry.getKey());
        }
        if (classes.size() > ProjectClasses.MAX_CLASSES)
            throw new IOException("Java 类与依赖（含 R）合计 " + classes.size() + " 个，超过加载清单上限 "
                    + ProjectClasses.MAX_CLASSES + " 个");
        return classes;
    }

    private static Image image(Map<String, byte[]> assets, byte[] dex, String title, CharSequence details,
                               AndroidInput android, BooleanSupplier cancelled, PhoneBundle.VmBuild lua,
                               int whole, MixedPack.Result mixed) throws IOException {
        check(cancelled);
        // Both embedded execution and export consume this exact archive. Never interpret assets
        // as resource declarations or look for a second copy in a mutable project directory.
        long checkStart = System.nanoTime();
        String resources = "";
        byte[] archive = assets.get("assets/" + ResourceArchive.NAME);
        if (archive != null) {
            var catalog = ResourceArchive.read(new ByteArrayInputStream(archive));
            for (String image : catalog.images())
                if (!assets.containsKey(image)) throw new IOException("缺少图片：" + image);
            if (catalog.fragmentCount() != 0)
                resources = "工程资源 " + catalog.references().size() + " 项，已合并 " + catalog.fragmentCount() + " 个分片";
            check(cancelled);
        }
        long resourceCheck = System.nanoTime() - checkStart;
        String code = UserCodeDigest.compute(assets, dex, android.nativeLibraries());
        if (!android.nativeLibraries().isEmpty()) {
            var abis = new TreeSet<String>();
            for (String path : android.nativeLibraries().keySet()) abis.add(path.split("/")[1]);
            resources += (resources.isEmpty() ? "" : "\n") + "JNI 原生库 " +
                    android.nativeLibraries().size() + " 个文件，支持 " + String.join("、", abis);
        }
        check(cancelled);
        // Keep the identity before the module details: the runner bounds each output event.
        String summary = resources.isEmpty() ? "" : "\n" + resources;
        if (!android.files().isEmpty()) summary += "\nAndroid 资源 " + android.files().size() + " 个文件" +
                (android.preview() == null ? "" : "，页面资源包已生成");
        return new Image(assets, dex, code, title + "\n用户代码 SHA-256  " + code + summary + details, resources, android,
                new Metrics(lua.compiled(), lua.reused(), lua.lookupNanos(), lua.bindNanos(), lua.emitNanos(),
                        lua.totalNanos(), whole, lua.partialModules(), lua.extractedFunctions(),
                        mixed == null ? 0 : mixed.javaNanos(), mixed == null ? 0 : mixed.dexNanos(),
                        mixed != null && mixed.dexReused(), resourceCheck));
    }

    private static void check(BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean()) throw new CancellationException();
    }

    private static IOException busy() { return new IOException("已有混合编译任务正在运行"); }
}
