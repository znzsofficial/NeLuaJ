package com.nekolaska.compiler;

import com.nekolaska.config.ModuleSelection;
import com.nekolaska.config.ProjectClasses;
import com.nekolaska.config.ProjectLibraries;
import com.nekolaska.language.RunSnapshot;
import java.io.*;
import java.util.*;
import java.util.zip.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;

public class PhoneLibrariesTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private static final String LIB = "libs/portable-1.0.jar";

    // Header-only ELF probe. Never use a native loader or assume the CI machine's ABI.
    private static byte[] elf(int machine) {
        var b = ByteBuffer.allocate(320).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(0x464c457f).put((byte) 2).put((byte) 1).put((byte) 1);
        b.position(16);
        b.putShort((short) 3).putShort((short) machine).putInt(1);
        b.putLong(32, 64).putShort(52, (short) 64).putShort(54, (short) 56).putShort(56, (short) 2);
        b.position(64);
        b.putInt(1).putInt(5).putLong(0).putLong(0).putLong(0).putLong(320).putLong(320).putLong(16384);
        b.putInt(2).putInt(4).putLong(176).putLong(176).putLong(176).putLong(48).putLong(48).putLong(8);
        b.putLong(5).putLong(240).putLong(6).putLong(248).putLong(0).putLong(0);
        return b.array();
    }

    private static byte[] nativeArchive(Map<String,byte[]> files) throws IOException {
        var output = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(output)) {
            zip.putNextEntry(new ZipEntry("AndroidManifest.xml"));
            zip.write("<manifest package='demo.lib'/>".getBytes(UTF_8));
            for (var file : files.entrySet()) {
                zip.putNextEntry(new ZipEntry(file.getKey()));
                zip.write(file.getValue());
            }
        }
        return output.toByteArray();
    }

    @Test public void jniRequiresExplicitTrustedExportAndIsNeverAnAsset() throws Exception {
        var inputs = new TreeMap<String,byte[]>();
        inputs.put("main.lua", "return 1".getBytes(UTF_8));
        String path = "jni/arm64-v8a/libprobe.so";
        byte[] bytes = elf(183);
        inputs.put("libs/probe.aar", nativeArchive(Map.of(path, bytes)));
        var runtime = assertThrows(IOException.class, () ->
                PhoneBuild.compileLinked(temp.getRoot(), inputs, ModuleSelection.VM, true, () -> false, "org.demo", f -> null));
        assertTrue(runtime.getMessage(), runtime.getMessage().contains("内置运行"));
        assertThrows(IOException.class, () ->
                PhoneBuild.compileExport(temp.getRoot(), inputs, ModuleSelection.VM, false, () -> false, "org.demo", f -> null));
        var image = PhoneBuild.compileExport(temp.getRoot(), inputs, ModuleSelection.VM, true,
                () -> false, "org.demo", f -> null);
        assertArrayEquals(bytes, image.android().nativeLibraries().get("lib/arm64-v8a/libprobe.so"));
        assertFalse(image.assets().keySet().stream().anyMatch(k -> k.endsWith(".so")));
        assertTrue(image.report().contains("arm64-v8a"));
        bytes[319] = 1;
        inputs.put("libs/probe.aar", nativeArchive(Map.of(path, bytes)));
        var changed = PhoneBuild.compileExport(temp.getRoot(), inputs, ModuleSelection.VM, true,
                () -> false, "org.demo", f -> null);
        assertNotEquals(image.codeSha256(), changed.codeSha256());
    }

    @Test public void rejectsInvalidElfAbiMixAndConflicts() throws Exception {
        String path = "jni/x86_64/libprobe.so";
        var probe = elf(62);
        var arm = elf(183);
        var aligned = Map.of(path, probe, "jni/arm64-v8a/libprobe.so", arm);
        var aar = nativeArchive(aligned);
        assertEquals(2, ProjectLibraries.read(Map.of("libs/a.aar", aar), () -> false).nativeLibraries().size());
        assertThrows(IOException.class, () -> ProjectLibraries.read(
                Map.of("libs/a.aar", aar, "libs/b.aar", aar), () -> false));
        var unaligned = elf(62);
        ByteBuffer.wrap(unaligned).order(ByteOrder.LITTLE_ENDIAN).putLong(112, 4096);
        for (var files : List.of(Map.of(path, arm), Map.of(path, Arrays.copyOf(probe, 64)), Map.of(path, unaligned),
                Map.of(path, probe, "jni/arm64-v8a/libother.so", arm), Map.of("jni/other/libx.so", probe),
                Map.of("jni/x86_64/not-a-lib.so", probe), Map.of("jni/x86_64/sub/libx.so", probe))) {
            byte[] invalid = nativeArchive(files);
            assertThrows(IOException.class, () -> ProjectLibraries.read(Map.of("libs/a.aar", invalid), () -> false));
        }
    }

    private static byte[] library() throws IOException {
        var buffer = new ByteArrayOutputStream();
        String path = "vendor/portable/NumberBox.class";
        try (var zip = new ZipOutputStream(buffer);
             var bytes = PhoneLibrariesTest.class.getResourceAsStream("/" + path)) {
            zip.putNextEntry(new ZipEntry(path));
            Objects.requireNonNull(bytes).transferTo(zip);
        }
        return buffer.toByteArray();
    }

    @Test public void binaryCompilerSectionHasItsOwnNamespaceAndBudget() throws Exception {
        assertEquals(ProjectLibraries.MAX_TOTAL, RunSnapshot.LIBRARY_TOTAL);
        assertEquals(ProjectLibraries.MAX_FILE, RunSnapshot.LIBRARY_LIMIT);
        assertEquals(ProjectLibraries.MAX_FILES, RunSnapshot.LIBRARIES);
        for (String p : List.of(LIB, "libs/foo.aar", "libs/.a.jar", "libs/../a.jar", "libs/nested/a.jar", "assets/a.jar"))
            assertEquals(p, ProjectLibraries.path(p), RunSnapshot.library(p));
        assertFalse(RunSnapshot.asset(LIB));
        var buffer = new ByteArrayOutputStream();
        var jar = library();
        var modules = Map.of("main.lua", "return 1");
        RunSnapshot.write(buffer, modules, Map.of(LIB, jar));
        var frozen = RunSnapshot.read(new ByteArrayInputStream(buffer.toByteArray()));
        assertArrayEquals(jar, frozen.get(LIB));
        assertThrows(IOException.class, () -> RunSnapshot.write(buffer, modules, Map.of("libs/a.dex", jar)));
        assertThrows(IOException.class, () -> RunSnapshot.write(buffer, modules, Map.of(LIB, new byte[RunSnapshot.LIBRARY_LIMIT + 1])));
        assertThrows(IOException.class, () -> PhoneBuild.compile(temp.getRoot(), frozen, ModuleSelection.VM, false, () -> false));
    }

    @Test public void jarIsLinkedOnceAndJavaCanCallItInVmMode() throws Exception {
        Assume.assumeTrue(PhoneBuild.hasD8());
        var input = new TreeMap<String,byte[]>();
        input.put("main.lua", "return 1".getBytes(UTF_8));
        input.put(LIB, library());
        var only = PhoneBuild.compile(temp.getRoot(), input, ModuleSelection.VM, true, () -> false);
        assertNotNull(only.dex());
        assertFalse(only.assets().containsKey(LIB));
        input.put("java/demo/Client.java", ("package demo; public class Client {" +
                "public static int value(){return vendor.portable.NumberBox.get();}}").getBytes(UTF_8));
        var mixed = PhoneBuild.compile(temp.getRoot(), input, ModuleSelection.VM, true, () -> false);
        assertFalse(Arrays.equals(only.dex(), mixed.dex()));
        assertEquals("demo.Client\nvendor.portable.NumberBox\n",
                new String(mixed.assets().get("assets/" + ProjectClasses.ASSET), UTF_8));
        input.put("libs/copy.jar", library());
        assertThrows(IOException.class, () -> PhoneBuild.compile(temp.getRoot(), input, ModuleSelection.VM, true, () -> false));
    }

    @Test public void precompiledLambdaIsAccountedForWithAndWithoutProjectSources() throws Exception {
        Assume.assumeTrue(PhoneBuild.hasD8());
        var generated = ProjectJavaCompiler.compile(Map.of("java/vendor/Task.java",
                "package vendor; public class Task { public static Runnable make(){return () -> {};}}".getBytes(UTF_8)),
                Map.of(), () -> false);
        var jar = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(jar)) {
            zip.putNextEntry(new ZipEntry("vendor/Task.class"));
            zip.write(generated.get("Lvendor/Task;"));
        }
        var inputs = new TreeMap<>(Map.of("main.lua", "return true".getBytes(UTF_8), LIB, jar.toByteArray()));
        var expected = new TreeSet<>(Set.of("vendor.Task", "vendor.Task$$ExternalSyntheticLambda0"));
        for (boolean withSource : new boolean[]{false, true}) {
            if (withSource) {
                inputs.put("java/demo/Page.java", "package demo; public class Page { Runnable run = vendor.Task.make(); }".getBytes(UTF_8));
                expected.add("demo.Page");
            }
            var image = PhoneBuild.compile(temp.getRoot(), inputs, ModuleSelection.VM, true, () -> false);
            assertEquals(expected, ProjectClasses.read(new ByteArrayInputStream(image.assets().get("assets/nelua.classes"))));
        }
    }
}
