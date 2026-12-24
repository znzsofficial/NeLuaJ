package com.nekolaska.editor

import com.nekolaska.editor.JavaSourceDeclarations.Member
import org.junit.Assert.*
import org.junit.Test

class JavaSourceDeclarationsTest {
    private fun members(body: String) = JavaSourceDeclarations.read(
        "package demo; import java.util.*; public final class Example { $body }", "demo.Example")

    @Test fun extractsPublicTypesAndDoesNotWalkIntoBodies() {
        val result = members("""
            public static final String LABEL = "}; public static int nope; {";
            // public int hidden;
            public Example(int value) {}
            private Example() {}
            @Deprecated public String text(final String s, int... indexes) throws Exception {
                char bracket = '}';
                class Inner { public String text; }
                return s;
            }
            public static class Nested { public int nested; }
            public static java.util.List<String> items(String[] names) { return null; }
            public int[] ids = new int[]{1,2};
            protected int field;
            public String text() { return LABEL; }
            /* public int hidden2; */
        """.trimIndent())
        assertEquals(listOf(
            Member("LABEL", "String", null, true),
            Member("<init>", "demo.Example", listOf("int"), false),
            Member("text", "String", listOf("String", "int[]"), false, varargs = true),
            Member("items", "java.util.List", listOf("String[]"), true),
            Member("ids", "int[]", null, false),
            Member("text", "String", emptyList(), false)
        ), result)
    }

    @Test fun onlyImplicitPublicConstructorsAreSynthesized() {
        assertEquals(listOf(Member("<init>", "demo.Example", emptyList(), false)), members(""))
        assertTrue(members("private Example() {}").isEmpty())
        assertTrue(members("Example(int x) {}").isEmpty())
        assertTrue(members("private Example(").isEmpty())
        val face = JavaSourceDeclarations.read("package demo; public interface Example { int test(); }", "demo.Example")
        assertEquals(listOf(Member("test", "int", emptyList(), false)), face)
    }

    @Test fun refusesMismatchesUntranslatedEscapesAndHugeBuffers() {
        for (source in listOf("package other; public class Example {}", "package demo; class Example {}",
                "package demo; public class Other {}"))
            assertTrue(JavaSourceDeclarations.read(source, "demo.Example").isEmpty())
        assertTrue(members("// \\u000a public int hidden;").isEmpty())
        assertTrue(members(" ".repeat(131072)).isEmpty())
        assertTrue(members(";".repeat(33000)).isEmpty())
    }
}
