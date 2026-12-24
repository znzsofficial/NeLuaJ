package com.nekolaska.config;

import com.nekolaska.layout.ResourceCatalog;
import org.junit.Test;
import java.io.*;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;

public class ProjectLibrariesTest {
    private static final String MANIFEST = "AndroidManifest.xml";
    private static final byte[] PLAIN = ("<manifest package='demo.lib' xmlns:android='http://schemas.android.com/apk/res/android'>"
            + "<uses-sdk android:minSdkVersion='26'/><application/></manifest>").getBytes(UTF_8);

    private static byte[] zip(Map<String,byte[]> files) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            for (var e : files.entrySet()) {
                zip.putNextEntry(new ZipEntry(e.getKey()));
                zip.write(e.getValue());
                zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    // Minimal Java 8 class fixture independent of the JDK that runs this suite.
    private static byte[] type(String name, String parent) throws IOException {
        var bytes = new ByteArrayOutputStream();
        var out = new DataOutputStream(bytes);
        out.writeInt(0xcafebabe);
        out.writeInt(52);
        out.writeShort(5);
        out.writeByte(1); out.writeUTF(name);
        out.writeByte(7); out.writeShort(1);
        out.writeByte(1); out.writeUTF(parent);
        out.writeByte(7); out.writeShort(3);
        out.writeShort(0x21); out.writeShort(2); out.writeShort(4);
        out.writeLong(0);
        return bytes.toByteArray();
    }

    private static ProjectLibraries read(Map<String,byte[]> input) throws IOException {
        return ProjectLibraries.read(input, () -> false);
    }

    /** Consumer has a Fieldref. Provider has a public static field of the same name. */
    private static byte[] styleable(boolean consumer, String descriptor) throws IOException {
        var bytes = new ByteArrayOutputStream();
        var out = new DataOutputStream(bytes);
        out.writeInt(0xcafebabe);
        out.writeInt(52);
        out.writeShort(consumer ? 11 : 7);
        out.writeByte(1); out.writeUTF(consumer ? "demo/Badge" : "demo/lib/R$styleable");
        out.writeByte(7); out.writeShort(1);
        out.writeByte(1); out.writeUTF("java/lang/Object");
        out.writeByte(7); out.writeShort(3);
        out.writeByte(1); out.writeUTF("Badge");
        out.writeByte(1); out.writeUTF(descriptor);
        if (consumer) {
            out.writeByte(1); out.writeUTF("demo/lib/R$styleable");
            out.writeByte(7); out.writeShort(7);
            out.writeByte(12); out.writeShort(5); out.writeShort(6);
            out.writeByte(9); out.writeShort(8); out.writeShort(9);
        }
        out.writeShort(0x21); out.writeShort(2); out.writeShort(4);
        out.writeShort(0);
        out.writeShort(consumer ? 0 : 1);
        if (!consumer) {
            out.writeShort(9); out.writeShort(5); out.writeShort(6); out.writeShort(0);
        }
        out.writeInt(0);
        return bytes.toByteArray();
    }

    @Test public void resolvesResourceFieldsAgainstActualLinkedBytesNotProvisionalRText() throws IOException {
        byte[] manifest = new String(PLAIN, UTF_8).replace("Version='26'", "Version='8' android:targetSdkVersion='29'")
                .getBytes(UTF_8);
        byte[] classes = zip(Map.of("demo/Badge.class", styleable(true, "[I")));
        var aar = zip(Map.of(MANIFEST, manifest, "classes.jar", classes,
                "res/values/attrs.xml", ("<resources><declare-styleable name='Badge'>" +
                "<attr name='badge_color' format='color'/></declare-styleable></resources>").getBytes(UTF_8),
                "R.txt", ("int attr badge_color 0x7f010001\nint[] styleable Badge { 0x7f010001 }\n" +
                        "int styleable Badge_badge_color 0\n").getBytes(UTF_8)));
        var libs = read(Map.of("libs/demo.aar", aar));
        assertEquals(Set.of("demo.lib"), libs.resourcePackages());
        assertEquals(8, libs.manifest().minSdk());
        String name = "demo.lib.R$styleable";
        assertThrows(IOException.class, () -> libs.verifyResources(Map.of()));
        assertThrows(IOException.class, () -> libs.verifyResources(Map.of(name, styleable(false, "I"))));
        assertThrows(IOException.class, () -> libs.verifyResources(Map.of(name, type("demo/lib/R$styleable", "java/lang/Object"))));
        libs.verifyResources(Map.of(name, styleable(false, "[I")));
        reject("libs/stray.jar", classes);
        reject("libs/provided.jar", zip(Map.of("demo/lib/R$styleable.class", styleable(false, "[I"))));
        reject("libs/bad.aar", zip(Map.of(MANIFEST,
                new String(manifest, UTF_8).replace("'29'", "'bad'").getBytes(UTF_8))));
    }
    private static void reject(String path, byte[] bytes) {
        assertThrows(IOException.class, () -> read(Map.of(path, bytes)));
    }

    @Test public void mergesJarAndAarInputsWithoutLoadingClasses() throws IOException {
        var a = type("demo/A", "java/lang/Object");
        var b = type("demo/B", "demo/A");
        var c = type("demo/C", "demo/B");
        byte[] raw = {1,2,3};
        var aar = zip(Map.of(MANIFEST, PLAIN, "assets/items/data.bin", raw,
                "classes.jar", zip(Map.of("demo/B.class", b)),
                "libs/core.jar", zip(Map.of("demo/C.class", c)),
                "res/values/names.xml", "<resources><string name='title'>Test</string></resources>".getBytes(UTF_8)));
        var result = read(Map.of("libs/base-1.0.jar", zip(Map.of("demo/A.class", a)), "libs/ui.aar", aar));
        assertEquals(Set.of("demo.A", "demo.B", "demo.C"), result.classes().keySet());
        assertArrayEquals(c, result.classes().get("demo.C"));
        assertArrayEquals(raw, result.assets().get("assets/items/data.bin"));
        assertEquals("Test", ResourceCatalog.parse(result.resources()).resolve("@string/title", "en", false));
        assertThrows(UnsupportedOperationException.class, () -> result.classes().clear());
    }

    @Test public void rejectsUnsafeEntriesUnsupportedSemanticsAndIncompleteArchives() throws IOException {
        for (String path : List.of("../lib.jar", "libs/a/b.jar", "libs/.jar", "libs/a.JAR", "libs/a.dex"))
            assertFalse(path, ProjectLibraries.path(path));
        for (String path : List.of("assets/../x", "assets\\x", "assets/nelua.classes", "assets/nelua.values",
                "assets/main.lua", "jni/x86_64/lib.so", "res/layout/card.xml", "resources.arsc", "classes.dex"))
            reject("libs/a.aar", zip(Map.of(MANIFEST, PLAIN, path, new byte[0])));
        for (String manifest : List.of("<manifest><application><service/></application></manifest>",
                "<manifest><uses-permission/></manifest>", "<!DOCTYPE manifest><manifest/>", "<manifest>"))
            reject("libs/a.aar", zip(Map.of(MANIFEST, manifest.getBytes(UTF_8))));
        reject("libs/a.aar", zip(Map.of("assets/x", PLAIN)));
        reject("libs/a.jar", new byte[128]);
        var jar = zip(Map.of("demo/A.class", type("demo/A", "java/lang/Object")));
        reject("libs/a.jar", Arrays.copyOf(jar, jar.length - 1));
        assertThrows(IOException.class, () -> read(Map.of("libs/a.jar", jar, "libs/b.jar", jar)));
        for (String name : List.of("demo/B", "demo/R$string", "java/lang/Object"))
            reject("libs/a.jar", zip(Map.of("demo/A.class", type(name, "java/lang/Object"))));
        reject("libs/a.jar", zip(Map.of("demo/A.class", type("demo/A", "other/R$color"))));
        reject("libs/a.jar", zip(Map.of("java/lang/A.class", type("java/lang/A", "java/lang/Object"))));
        var asset = zip(Map.of(MANIFEST, PLAIN, "assets/x", PLAIN));
        var other = zip(Map.of(MANIFEST, PLAIN, "assets/X", PLAIN));
        assertThrows(IOException.class, () -> read(Map.of("libs/a.aar", asset, "libs/b.aar", other)));
    }

    @Test public void limitsInflatedDataAndCancelsDuringStreaming() throws IOException {
        byte[] data = zip(Map.of(MANIFEST, PLAIN, "assets/big", new byte[ProjectLibraries.MAX_FILE + 1]));
        reject("libs/a.aar", data);
        var ticks = new AtomicInteger();
        assertThrows(CancellationException.class, () -> ProjectLibraries.read(
                Map.of("libs/a.aar", data), () -> ticks.incrementAndGet() > 12));
        var many = new HashMap<String,byte[]>();
        for (int i = 0; i <= ProjectLibraries.MAX_FILES; i++) many.put("libs/a" + i + ".aar", data);
        assertThrows(IOException.class, () -> read(many));
    }

    @Test public void multiReleaseSelectsOnlyLocalBaselineAndPreservesNestedNotices() throws IOException {
        byte[] base = type("demo/A", "java/lang/Object");
        byte[] newer = type("demo/A", "demo/Other");
        newer[7] = 65;
        byte[] notice = "Example license\n".getBytes(UTF_8);
        var entries = new LinkedHashMap<String,byte[]>();
        entries.put("META-INF/versions/21/demo/A.class", newer);
        entries.put("META-INF/maven/org.example/a/pom.xml", "<project/>".getBytes(UTF_8));
        entries.put("META-INF/maven/org.example/a/pom.properties", "version=1".getBytes(UTF_8));
        entries.put("META-INF/LICENSE.txt", notice);
        entries.put("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\r\nMulti-Release: true\r\n\r\n".getBytes(UTF_8));
        reject("libs/a.jar", zip(entries));
        entries.put("demo/A.class", base);
        var aar = zip(Map.of(MANIFEST, PLAIN, "META-INF/NOTICE", notice, "libs/a.jar", zip(entries)));
        var output = read(Map.of("libs/pkg.aar", aar));
        assertEquals(Set.of("demo.A"), output.classes().keySet());
        assertArrayEquals(base, output.classes().get("demo.A"));
        assertTrue(output.assets().isEmpty());
        assertArrayEquals(notice, output.notices().get("assets/nelua-notices/pkg.aar/libs/a.jar/LICENSE.txt"));
        assertArrayEquals(notice, output.notices().get("assets/nelua-notices/pkg.aar/NOTICE"));
        entries.remove("META-INF/MANIFEST.MF");
        reject("libs/a.jar", zip(entries));
        entries.remove("META-INF/versions/21/demo/A.class");
        entries.put("META-INF/services/demo.Spi", "demo.A".getBytes(UTF_8));
        reject("libs/a.jar", zip(entries));
        reject("libs/a.jar", zip(Map.of("META-INF/LICENSE", new byte[131073])));
        reject("libs/a.aar", zip(Map.of(MANIFEST, PLAIN, "assets/nelua-notices/user", notice)));
    }

    @Test public void keepsNativeResourcesSeparateAndRejectsDuplicateResourceIds() throws IOException {
        byte[] layout = "<TextView/>".getBytes(UTF_8);
        byte[] values = "<resources><string name='hello'>Hi</string></resources>".getBytes(UTF_8);
        byte[] drawable = "<shape/>".getBytes(UTF_8);
        var aar = zip(Map.of(MANIFEST, PLAIN, "res/layout-land/card.xml", layout,
                "res/drawable-night/icon.xml", drawable, "res/values/labels.xml", values,
                "res/raw/data.bin", new byte[]{1}, "R.txt", "int layout card 0x0\nint raw data 0x0".getBytes(UTF_8)));
        var output = read(Map.of("libs/a.aar", aar));
        assertEquals(4, output.androidResources().size());
        assertEquals(1, output.resources().size());
        assertArrayEquals(layout, output.androidResources().get("res/layout-land/card.xml"));
        assertArrayEquals(values, output.androidResources().entrySet().stream()
                .filter(entry -> entry.getKey().startsWith("res/values/nelua_lib_"))
                .findFirst().orElseThrow().getValue());
        byte[] other = zip(Map.of(MANIFEST, PLAIN, "res/drawable-night/icon.png", new byte[]{1}));
        assertThrows(IOException.class, () -> read(Map.of("libs/a.aar", aar, "libs/b.aar", other)));
        for (String path : List.of("res/raw/Bad.txt", "res/layout/_x.xml", "res/raw/evil.dex",
                "res/raw/1.bin", "res/layout/sub/file.xml", "res/drawable-v24/icon.arsc"))
            reject("libs/a.aar", zip(Map.of(MANIFEST, PLAIN, path, layout)));
        reject("libs/a.aar", zip(Map.of(MANIFEST, PLAIN, "res/layout/test.xml",
                "<!DOCTYPE test><test/>".getBytes(UTF_8))));
    }
}
