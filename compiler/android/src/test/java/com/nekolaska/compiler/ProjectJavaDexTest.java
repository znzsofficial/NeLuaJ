package com.nekolaska.compiler;

import com.nekolaska.config.ModuleSelection;
import com.nekolaska.config.ProjectClasses;
import com.nekolaska.language.RunDiagnostic;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

public class ProjectJavaDexTest {
    @Rule public TemporaryFolder dir = new TemporaryFolder();
    private static final String FILE = "java/demo/Greeting.java";
    private static final String SOURCE = """
            package demo;
            public class Greeting {
                public static String text() { return "First"; }
            }
            """;

    private static Map<String, byte[]> snapshot(String source) {
        return Map.of(FILE, source.getBytes(UTF_8),
                "main.lua", """
                    import "demo.Greeting"
                    local format = require("format")
                    return format(Greeting.text())
                    """.getBytes(UTF_8),
                "format.lua", "return function(s) return s .. '!' end".getBytes(UTF_8));
    }

    @Test public void untrustedSourcesAreRejectedBeforeToolchainLookup() {
        var error = assertThrows(IOException.class, () ->
                PhoneBuild.compile(dir.getRoot(), snapshot(SOURCE), ModuleSelection.VM, false, () -> false));
        assertTrue(error.getMessage(), error.getMessage().contains("trustedJava")
                || error.getMessage().contains("信任") || error.getMessage().contains("可信"));
    }

    private static final String FLIP = "java/cards/Flip.java";

    private static Map<String, byte[]> cards(String variant) throws IOException {
        var root = Path.of("../../samples/lua-cards/mixed");
        var files = new java.util.TreeMap<String, byte[]>();
        for (String path : List.of("nelua.json", "main.lua", "java/cards/Card.java", FLIP)) {
            Path input = path.equals(FLIP) && !variant.equals("anonymous")
                    ? root.resolve("variants/" + variant + "/Flip.java") : root.resolve("phone/" + path);
            files.put(path, Files.readAllBytes(input));
        }
        return files;
    }

    @Test public void flipListenerClassesMatchDexAndLoaderInventory() throws Exception {
        assumeTrue(PhoneBuild.hasD8());
        for (String variant : List.of("anonymous", "default")) {
            var files = cards(variant);
            var expected = new java.util.TreeSet<>(Set.of("cards.Card", "cards.Flip", "cards.Flip$1"));
            if (variant.equals("default")) expected.add("cards.Flip$Listener");
            var classes = ProjectJavaCompiler.compile(files, Map.of(), () -> false);
            var image = PhoneBuild.compile(dir.getRoot(), files, ModuleSelection.forPage(true, false, List.of()),
                    true, () -> false);
            var inventory = image.assets().get("assets/nelua.classes");
            assertEquals(variant, expected, ProjectClasses.read(new ByteArrayInputStream(inventory)));
            assertEquals(expected.size(), classes.size());
            String dex = new String(image.dex(), ISO_8859_1);
            for (String name : expected) {
                String descriptor = "L" + name.replace('.', '/') + ";";
                assertTrue(descriptor, classes.containsKey(descriptor));
                var header = java.nio.ByteBuffer.wrap(classes.get(descriptor));
                assertEquals(0xCAFEBABE, header.getInt());
                assertEquals(52, header.getShort(6));
                assertTrue(descriptor, dex.contains(descriptor));
            }
            System.out.println(variant + " " + image.codeSha256() + " " + image.dex().length + " B " + expected);
        }
    }

    @Test public void flipExpressionsHaveVerifiedHelpersAcrossCacheHitsAndEdits() throws Exception {
        assumeTrue(PhoneBuild.hasD8());
        var selection = ModuleSelection.forPage(true, false, List.of());
        for (String variant : List.of("lambda", "reference")) {
            var files = cards(variant);
            var output = ProjectJavaCompiler.compile(files, Map.of(), () -> false);
            assertTrue(new String(output.get("Lcards/Flip;"), ISO_8859_1).contains("LambdaMetafactory"));
            var image = PhoneBuild.compile(dir.getRoot(), files, selection, true, () -> false);
            var inventory = image.assets().get("assets/nelua.classes");
            var names = ProjectClasses.read(new ByteArrayInputStream(inventory));
            assertEquals(Set.of("cards.Flip", "cards.Card", "cards.Flip$$ExternalSyntheticLambda0"), names);
            var warm = PhoneBuild.compile(dir.getRoot(), files, selection, true, () -> false);
            assertTrue(warm.report(), warm.report().contains("D8 复用"));
            assertArrayEquals(image.dex(), warm.dex());
            assertArrayEquals(inventory, warm.assets().get("assets/nelua.classes"));
            assertThrows(java.util.concurrent.CancellationException.class, () ->
                    PhoneBuild.compile(dir.getRoot(), files, selection, true, () -> true));
            files.remove("java/cards/Card.java");
            var failure = assertThrows(IOException.class, () -> PhoneBuild.compile(dir.getRoot(), files, selection, true, () -> false));
            var diagnostic = RunDiagnostic.from(failure);
            assertEquals(FLIP, diagnostic.module());
            assertEquals(7, diagnostic.line());
            assertEquals(9, diagnostic.column());
            var edited = PhoneBuild.compile(dir.getRoot(), cards("anonymous"), selection, true, () -> false);
            assertNotEquals(image.codeSha256(), edited.codeSha256());
            assertFalse(new String(edited.assets().get("assets/nelua.classes"), UTF_8).contains("$$"));
            System.out.println(variant + " " + image.codeSha256() + " " + image.dex().length + " B " + names);
        }
    }

    @Test public void missingToolchainCannotSilentlyDropJavaEvenInLuaVmMode() {
        if (PhoneBuild.hasD8()) {
            assertNotNull(PhoneBuild.class.getResource("/nelua-platform.zip"));
            return;
        }
        var error = assertThrows(IOException.class, () ->
                PhoneBuild.compile(dir.getRoot(), snapshot(SOURCE), ModuleSelection.VM, true, () -> false));
        assertTrue(error.getMessage(), error.getMessage().contains("Java") || error.getMessage().contains("D8"));
    }

    @Test public void multipleOwnersAndUserInnerClassesStayDistinctInVmMode() throws Exception {
        assumeTrue(PhoneBuild.hasD8());
        var source = """
                package demo;
                public class Greeting {
                    static class Inner { Runnable task = () -> {}; }
                    static class User {}
                    Runnable first = () -> {};
                    Runnable second = this::work;
                    void work() {}
                    public static String text() { return "ok"; }
                }
                """;
        var image = compile(source, ModuleSelection.VM);
        var names = ProjectClasses.read(new ByteArrayInputStream(image.assets().get("assets/nelua.classes")));
        assertEquals(Set.of("demo.Greeting", "demo.Greeting$Inner", "demo.Greeting$User",
                "demo.Greeting$$ExternalSyntheticLambda0", "demo.Greeting$$ExternalSyntheticLambda1",
                "demo.Greeting$Inner$$ExternalSyntheticLambda0"), names);
        var conflict = source.replace("class User", "class $ExternalSyntheticLambda0");
        assertThrows(IOException.class, () -> compile(conflict, ModuleSelection.VM));
    }

    @Test public void inventoryIncludesGeneratedResourcesAndLambdasButExcludesLua() throws Exception {
        assumeTrue(PhoneBuild.hasD8());
        var auto = ModuleSelection.forPage(false, false, List.of());
        PhoneBuild.ResourceLinker linker = files -> new PhoneBuild.Symbols(
                Map.of("id", Map.of("title", 0x7f010001)), Map.of(), null);
        var fields = new StringBuilder("Runnable task = () -> {};\n");
        // Greeting, R, R$id and one D8 helper occupy the other four slots.
        for (int i = 0; i < ProjectClasses.MAX_CLASSES - 4; i++)
            fields.append("static class Item").append(i).append(" {}\n");
        var full = snapshot(SOURCE.replace("public static String", fields + "public static String"));
        var image = PhoneBuild.compileLinked(dir.getRoot(), full, auto, true, () -> false, "demo.app", linker);
        var names = ProjectClasses.read(new ByteArrayInputStream(image.assets().get("assets/nelua.classes")));
        assertEquals(ProjectClasses.MAX_CLASSES, names.size());
        assertTrue(names.containsAll(Set.of("demo.app.R", "demo.app.R$id", "demo.Greeting$$ExternalSyntheticLambda0")));
        assertTrue(image.report(), image.report().contains("合并 DEX"));

        var over = snapshot(SOURCE.replace("public static String", fields + "Runnable extra = () -> {}; public static String"));
        var failure = assertThrows(IllegalStateException.class, () -> PhoneBuild.compileLinked(
                dir.getRoot(), over, auto, true, () -> false, "demo.app", linker));
        assertTrue(failure.getMessage(), failure.getMessage().contains("Lambda 合成类 2 个"));
        assertTrue(failure.getMessage(), failure.getMessage().contains("加载清单上限 " + ProjectClasses.MAX_CLASSES));
        var warm = PhoneBuild.compileLinked(dir.getRoot(), full, auto, true, () -> false, "demo.app", linker);
        assertTrue(warm.report(), warm.report().contains("D8 复用"));
        assertArrayEquals(image.dex(), warm.dex());
    }

    private PhoneBuild.Image compile(String source, ModuleSelection selection) throws Exception {
        return PhoneBuild.compile(dir.getRoot(), snapshot(source), selection, true, () -> false);
    }

    @Test public void reuseRequiresTheWholeClassSetButNotVmOnlyEdits() throws Exception {
        assumeTrue(PhoneBuild.hasD8());
        var auto = ModuleSelection.forPage(false, false, List.of());
        var source = SOURCE.replace("First", "CacheProbe");
        var original = compile(source, auto);
        checkImage(original, true);
        byte[] expected = original.dex().clone();
        original.dex()[0] = 0;
        var draft = new java.util.TreeMap<>(snapshot(source));
        draft.put("main.lua", new String(draft.get("main.lua"), UTF_8)
                .replace("return format(Greeting.text())", "return format(Greeting.text()), 42").getBytes(UTF_8));
        var warm = PhoneBuild.compile(dir.getRoot(), draft, auto, true, () -> false);
        assertTrue(warm.report(), warm.report().contains("D8 复用"));
        assertTrue(warm.report(), warm.report().contains("合并 DEX " + warm.dex().length + " B"));
        assertTrue(warm.report(), warm.report().contains("Java 编译"));
        assertArrayEquals(expected, warm.dex());
        assertNotEquals(original.codeSha256(), warm.codeSha256());
        assertThrows(IOException.class, () -> PhoneBuild.compile(dir.getRoot(), draft, auto, false, () -> false));
        assertThrows(java.util.concurrent.CancellationException.class,
                () -> PhoneBuild.compile(dir.getRoot(), draft, auto, true, () -> true));

        draft.put("format.lua", "return function(s) return s .. 'new format' end".getBytes(UTF_8));
        var changed = PhoneBuild.compile(dir.getRoot(), draft, auto, true, () -> false);
        assertTrue(changed.report(), changed.report().contains("D8 已编译"));
        assertFalse(java.util.Arrays.equals(expected, changed.dex()));
        draft.put(FILE, source.replace("CacheProbe", "NewJava").getBytes(UTF_8));
        var javaChanged = PhoneBuild.compile(dir.getRoot(), draft, auto, true, () -> false);
        assertTrue(javaChanged.report(), javaChanged.report().contains("D8 已编译"));
        assertFalse(java.util.Arrays.equals(changed.dex(), javaChanged.dex()));
        var javaOnly = PhoneBuild.compile(dir.getRoot(), draft, ModuleSelection.VM, true, () -> false);
        checkImage(javaOnly, false);
        assertTrue(javaOnly.report(), javaOnly.report().contains("D8 已编译"));
        assertTrue(javaOnly.report(), javaOnly.report().contains("Lua AOT 覆盖 0/2 个模块"));
        assertTrue(javaOnly.report(), javaOnly.report().contains("Java DEX " + javaOnly.dex().length + " B"));
        assertFalse(javaOnly.report().contains("运行收益"));
    }

    private static void checkImage(PhoneBuild.Image image, boolean mixed) throws IOException {
        var assets = image.assets();
        assertTrue(assets.containsKey("assets/main.luac"));
        assertEquals(!mixed, assets.containsKey("assets/format.luac"));
        assertFalse(assets.keySet().stream().anyMatch(path -> path.endsWith(".java")
                || path.endsWith(".class") || path.endsWith(".jar")));
        var inventory = assets.get("assets/nelua.classes");
        assertNotNull(inventory);
        assertEquals(Set.of("demo.Greeting"), ProjectClasses.read(new ByteArrayInputStream(inventory)));
        assertNotNull(image.dex());
        String dex = new String(image.dex(), ISO_8859_1);
        assertTrue(dex.contains("Ldemo/Greeting;"));
        assertEquals(mixed, dex.contains("Lcom/nekolaska/generated/Chunk_"));
        assertFalse(dex.contains("Lorg/eclipse/jdt/"));
        assertFalse(dex.contains("Lcom/android/tools/r8/"));
    }

    @Test public void javaSurvivesVmSelectionAndSharesDexWithCompiledLua() throws Exception {
        assumeTrue(PhoneBuild.hasD8());
        checkImage(compile(SOURCE, ModuleSelection.VM), false);
        checkImage(compile(SOURCE, ModuleSelection.forPage(false, false, List.of())), true);
    }

    @Test public void wrappedMultiSourceDiagnosticRetainsDraftPathAndUtf16ColumnAcrossIpc() {
        assumeTrue(PhoneBuild.hasD8());
        var files = new java.util.TreeMap<>(snapshot(SOURCE));
        String path = "java/demo/util/Format.java";
        String draft = "package demo.util;\r\npublic class Format {\r\n"
                + "  public static int value() { /* 🌟 */ return missing(); }\r\n}";
        files.put(path, draft.getBytes(UTF_8));
        int offset = draft.indexOf("missing");
        int column = offset - draft.lastIndexOf('\n', offset);
        for (var selection : List.of(ModuleSelection.VM, ModuleSelection.forPage(false, false, List.of()))) {
            var failure = assertThrows(IOException.class, () ->
                    PhoneBuild.compile(dir.getRoot(), files, selection, true, () -> false));
            var diagnostic = RunDiagnostic.from(new IOException("main.lua:1: build failed", failure));
            var reply = new java.util.HashMap<String, String>();
            diagnostic.write(reply::put);
            var restored = RunDiagnostic.read(reply::get);
            assertEquals(path, restored.module());
            assertEquals(3, restored.line());
            assertEquals(column, restored.column());
            assertTrue(restored.message().contains("missing"));
        }
    }

    @Test public void failedDraftReportsItsJavaPositionAndTheNextEditChangesIdentity() throws Exception {
        assumeTrue(PhoneBuild.hasD8());
        var first = compile(SOURCE, ModuleSelection.VM);
        String bad = SOURCE.replace("\"First\"", "missing()");
        int column = bad.indexOf("missing") - bad.lastIndexOf('\n', bad.indexOf("missing"));
        var error = assertThrows(IOException.class, () -> compile(bad, ModuleSelection.VM));
        assertTrue(error.getMessage(), error.getMessage().contains(FILE + ":3:" + column + ":"));
        var edited = compile(SOURCE.replace("First", "Second"), ModuleSelection.VM);
        assertNotEquals(first.codeSha256(), edited.codeSha256());
        assertArrayEquals(first.assets().get("assets/main.luac"), edited.assets().get("assets/main.luac"));
        assertTrue(new String(edited.dex(), ISO_8859_1).contains("Second"));
    }
}
