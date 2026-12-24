package com.nekolaska.compiler;

import org.junit.Test;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;

public class ProjectClasspathTest {
    private static final String PATH = "java/demo/Screen.java";
    private static final Map<String, byte[]> CONSUMER = Map.of(PATH, """
            package demo;
            import local.sdk.Label;
            public class Screen {
                public String read(Label.Item value) { return Label.text(value); }
            }
            """.getBytes(UTF_8));

    private static Map<String, byte[]> library(String type) throws IOException {
        var generated = ProjectJavaCompiler.compile(Map.of("java/local/sdk/Label.java", """
                package local.sdk;
                public final class Label {
                    static int init = fail();
                    private static int fail() { throw new IllegalStateException("must not run"); }
                    public static class Item { }
                    public static %s text(Item value) { return %s; }
                }
                """.formatted(type, type.equals("String") ? "\"ok\"" : "1").getBytes(UTF_8)), () -> false);
        return Map.of("local.sdk.Label", generated.get("Llocal/sdk/Label;"),
                "local.sdk.Label$Item", generated.get("Llocal/sdk/Label$Item;"));
    }

    @Test public void missingImportsKeepTheOriginalPositionAndDistinguishTheirSource() {
        for (var entry : Map.of("java.io.File", "平台声明", "android.media.MediaPlayer", "平台声明",
                "androidx.core.view.ViewCompat", "运行底包", "com.google.android.material.button.MaterialButton", "运行底包",
                "local.sdk.Label", "传递依赖", "org.example.luaflip.R", "生成的 R 类").entrySet()) {
            String source = "package demo;\nimport " + entry.getKey() + ";\npublic class Screen {}";
            var error = assertThrows(ProjectJavaCompiler.Failure.class, () ->
                    ProjectJavaCompiler.compile(Map.of(PATH, source.getBytes(UTF_8)), () -> false));
            assertEquals(2, error.line());
            assertEquals(8, error.column());
            assertTrue(error.getMessage(), error.getMessage().contains(entry.getValue()));
        }
    }

    @Test public void rawTextAndDrawableSignaturesAreUsableWithoutExternalLibraries() throws IOException {
        String source = """
                package demo;
                import java.io.*;
                import android.widget.ImageView;
                import android.graphics.drawable.ColorDrawable;
                public class Screen {
                    String load(ImageView view, int id) throws IOException {
                        view.setImageDrawable(new ColorDrawable(123));
                        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                                view.getContext().getResources().openRawResource(id), "UTF-8"))) {
                            return reader.readLine();
                        }
                    }
                }
                """;
        assertEquals(Set.of("Ldemo/Screen;"), ProjectJavaCompiler.compile(Map.of(PATH, source.getBytes(UTF_8)),
                () -> false).keySet());
    }

    @Test public void externalSignaturesNeverLeakIntoOutputOrOtherBuilds() throws IOException {
        var classes = library("String");
        assertEquals(Set.of("Ldemo/Screen;"),
                ProjectJavaCompiler.compile(CONSUMER, classes, () -> false).keySet());
        assertTrue(ProjectJavaCompiler.compile(Map.of(), classes, () -> false).isEmpty());
        assertThrows(ProjectJavaCompiler.Failure.class, () -> ProjectJavaCompiler.compile(CONSUMER, () -> false));
        var changed = library("int");
        var failure = assertThrows(ProjectJavaCompiler.Failure.class,
                () -> ProjectJavaCompiler.compile(CONSUMER, changed, () -> false));
        assertEquals(PATH, failure.path());
        assertEquals(4, failure.line());
        assertFalse(JavaPlatformTypes.open(() -> false).isPackage(null, "local".toCharArray()));
    }

    @Test public void freezeBeforeLookupAndRejectMismatchesEvenIfUnused() throws IOException {
        var classes = library("String");
        var env = JavaPlatformTypes.open(classes, () -> false);
        var bytes = classes.get("local.sdk.Label");
        for (String alias : new String[]{"java.lang.String", "other.Name", "local/sdk/Label", "Llocal/sdk/Label;"}) {
            assertThrows(IOException.class, () -> ProjectJavaCompiler.compile(Map.of(), Map.of(alias, bytes), () -> false));
        }
        bytes[0] = 0;
        assertNotNull(env.findType("Label".toCharArray(), new char[][]{"local".toCharArray(), "sdk".toCharArray()}));
        assertThrows(IOException.class, () -> ProjectJavaCompiler.compile(CONSUMER, classes, () -> false));
    }

    @Test public void projectCannotReplacePrimaryOrNestedDependency() throws IOException {
        var classes = library("String");
        var source = Map.of("java/local/sdk/Label.java", """
                package local.sdk;
                public class Label { public static class Item {} }
                """.getBytes(UTF_8));
        var overlaps = new HashMap<>(classes);
        assertThrows(IOException.class, () -> ProjectJavaCompiler.compile(source, overlaps, () -> false));
        overlaps.remove("local.sdk.Label");
        assertThrows(IOException.class, () -> ProjectJavaCompiler.compile(source, overlaps, () -> false));
    }

    @Test public void cancelledClasspathCannotPolluteNextSession() throws IOException {
        var classes = library("String");
        var checks = new AtomicInteger();
        assertThrows(CancellationException.class,
                () -> JavaPlatformTypes.open(classes, () -> checks.incrementAndGet() >= 4));
        assertFalse(JavaPlatformTypes.open(() -> false).contains("local/sdk/Label"));
    }
}
