package com.nekolaska.compiler;

import org.junit.Test;

import java.io.IOException;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;

public class ProjectJavaCompilerTest {
    private static final String FILE = "java/demo/Example.java";
    private static final String VALUE = "package demo; public class Example { public int value() { return 42; } }";
    private static Map<String, byte[]> compile(String text) throws IOException {
        return ProjectJavaCompiler.compile(Map.of(FILE, text.getBytes(UTF_8)), () -> false);
    }

    @Test public void compileManySmallSourcesBeyondOldAggregateLimit() throws IOException {
        var files = new java.util.LinkedHashMap<String, byte[]>();
        for (int i = 0; i < 80; i++) {
            String source = "package demo; public class Item" + i + " {} /*" + "x".repeat(8192) + "*/";
            files.put("java/demo/Item" + i + ".java", source.getBytes(UTF_8));
        }
        assertEquals(80, ProjectJavaCompiler.compile(files, () -> false).size());
    }

    @Test public void compileDraftAndDependencyTogetherAndInvalidateOnEdit() throws IOException {
        String consumer = """
                package demo;
                import demo.net.Label;
                public class Example {
                    public static class Nested {}
                    public String text(android.view.View v) { return Label.value(v.getId()); }
                }
                """;
        var draft = Map.of("main.lua", "return 1".getBytes(UTF_8), FILE, consumer.getBytes(UTF_8),
                "java/demo/net/Label.java",
                "package demo.net; public class Label {public static String value(int i){return \"#\" + i;}}".getBytes(UTF_8));
        var outputs = ProjectJavaCompiler.compile(draft, () -> false);
        assertEquals(Set.of("Ldemo/Example;", "Ldemo/Example$Nested;", "Ldemo/net/Label;"), outputs.keySet());
        for (var bytes : outputs.values()) assertEquals(52, bytes[7]);
        var first = compile(VALUE);
        assertFalse(Arrays.equals(first.get("Ldemo/Example;"), compile(VALUE.replace("42","43")).get("Ldemo/Example;")));
        assertThrows(ProjectJavaCompiler.Failure.class, () -> compile(consumer));
    }

    @Test public void originalUtf16PositionAndNoHostClasspath() {
        String bad = "package demo;\r\npublic class Example { void f(){ /* 🌟 */ missing(); }}";
        var error = assertThrows(ProjectJavaCompiler.Failure.class, () -> compile(bad));
        assertEquals(FILE, error.path());
        assertEquals(2, error.line());
        assertEquals(bad.indexOf("missing") - bad.indexOf('\n'), error.column());
        assertThrows(ProjectJavaCompiler.Failure.class, () -> compile(
                "package demo; class Example { org.junit.Test test; }"));
        assertThrows(ProjectJavaCompiler.Failure.class, () -> compile("package wrong; class Example {}"));
        assertThrows(ProjectJavaCompiler.Failure.class, () -> compile("package demo; class Extra {}"));
    }

    @Test public void lambdaAndReferenceKeepMissingTargetPosition() throws Exception {
        assertEquals(1, compile("package demo; class Example { Runnable r = () -> {}; }").size());
        assertThrows(ProjectJavaCompiler.Failure.class, () -> compile(
                "package demo; class Example { java.lang.invoke.LambdaMetafactory hidden; }"));
        for (String expression : new String[]{"() -> missing()", "this::missing", "MissingType::run"}) {
            String line = "  Runnable r = " + expression + ";";
            var error = assertThrows(ProjectJavaCompiler.Failure.class, () ->
                    compile("package demo; class Example {\r\n" + line + "\r\n}"));
            assertEquals(error.getMessage(), 2, error.line());
            assertTrue(error.getMessage(), error.column() >= line.indexOf(expression) + 1);
        }
    }

    @Test public void packageMismatchPointsAtTheDeclarationEvenAfterComments() {
        String source = "// package demo;\r\n/* ignored */\r\npackage wrong;\r\npublic class Example {}";
        var error = assertThrows(ProjectJavaCompiler.Failure.class, () -> compile(source));
        assertEquals(FILE, error.path());
        assertEquals(3, error.line());
        assertEquals(9, error.column());
        assertThrows(ProjectJavaCompiler.Failure.class, () -> compile("public class Example {}"));
    }

    @Test public void rejectInvalidInputBeforeOpeningPlatform() throws IOException {
        assertTrue(ProjectJavaCompiler.compile(Map.of("main.lua", new byte[0]), () -> false).isEmpty());
        for (var invalid : java.util.List.of(Map.of(FILE, new byte[]{(byte)0xff}),
                Map.of(FILE, new byte[128 * 1024 + 1]), Map.of("java/demo/../A.java", new byte[0]),
                Map.of("java/android/widget/Button.java", new byte[0]),
                Map.of(FILE, new byte[0], FILE.toLowerCase(java.util.Locale.ROOT), new byte[0]))) {
            assertThrows(ProjectJavaCompiler.Failure.class,
                    () -> ProjectJavaCompiler.compile(invalid, () -> false));
        }
    }

    @Test public void cancellationStillWorksOnWarmPlatform() throws IOException {
        compile(VALUE);
        var calls = new AtomicInteger();
        assertThrows(CancellationException.class, () -> ProjectJavaCompiler.compile(
                Map.of(FILE, VALUE.getBytes(UTF_8)), () -> calls.incrementAndGet() > 2));
        assertTrue(compile(VALUE).containsKey("Ldemo/Example;"));
    }
}
