package com.nekolaska.compiler;

import com.nekolaska.config.LibraryIndex;
import org.junit.Test;

import java.io.IOException;
import java.util.*;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

public class ResourceClassesTest {
    private static final int ID = 0x7f010042, ATTR = 0x7f020001;
    private static final Map<String,Map<String,Integer>> IDS = Map.of(
            "id", Map.of("screen.title", ID),
            "styleable", Map.of("Circle_border", 1, "Circle_android_enabled", 0));

    private static Map<String,byte[]> symbols(int[] attrs) throws IOException {
        return ResourceClasses.generate(Set.of("demo.app", "vendor.circle"), IDS, Map.of("Circle", attrs));
    }

    @Test public void constantsAndArraysLinkAcrossPackagesWithoutACompiler() throws Exception {
        int[] attrs = {0x0101000e, ATTR};
        var classes = symbols(attrs);
        var again = symbols(attrs);
        assertEquals(6, classes.size());
        classes.forEach((name, bytes) -> assertArrayEquals(name, bytes, again.get(name)));
        attrs[0] = 0;
        assertEquals(classes.keySet(), LibraryIndex.read(classes).types().keySet());
        // Only load the generator's own closed test inputs, never library or project code.
        var loader = new ClassLoader(getClass().getClassLoader()) {
            @Override protected Class<?> findClass(String name) throws ClassNotFoundException {
                byte[] bytes = classes.get(name);
                if (bytes == null) throw new ClassNotFoundException(name);
                return defineClass(name, bytes, 0, bytes.length);
            }
        };
        for (String pkg : List.of("demo.app", "vendor.circle")) {
            var outer = loader.loadClass(pkg + ".R");
            var id = loader.loadClass(pkg + ".R$id");
            var style = loader.loadClass(pkg + ".R$styleable");
            assertEquals(Set.of(id, style), Set.of(outer.getDeclaredClasses()));
            assertSame(outer, id.getDeclaringClass());
            assertEquals(ID, id.getField("screen_title").getInt(null));
            int[] values = (int[]) style.getField("Circle").get(null);
            assertArrayEquals(new int[]{0x0101000e, ATTR}, values);
            assertEquals(ATTR, values[style.getField("Circle_border").getInt(null)]);
        }
    }

    @Test public void rejectInvalidNamesOrAmbiguousJavaAliases() {
        for (String pkg : List.of("android.foo", "bad..pkg", "class.demo", "demo/invalid"))
            assertThrows(IOException.class, () -> ResourceClasses.generate(Set.of(pkg), IDS));
        for (String name : List.of("class", "bad-name", "1prefix", "id$field", ""))
            assertThrows(IOException.class, () -> ResourceClasses.generate(Set.of("demo"),
                    Map.of("id", Map.of(name, ID))));
        assertThrows(IOException.class, () -> ResourceClasses.generate(Set.of("demo"),
                Map.of("id", Map.of("title.primary", ID, "title_primary", ID + 1))));
        assertThrows(IOException.class, () -> ResourceClasses.generate(Set.of("demo"),
                IDS, Map.of("Circle.border", new int[]{ATTR})));
        assertThrows(IOException.class, () -> symbols(new int[65536]));
    }

    @Test public void ecjResolvesNestedSymbolsAndD8AcceptsTheCompleteSet() throws Exception {
        assumeTrue(MixedPack.AVAILABLE);
        var classes = symbols(new int[]{0x0101000e, ATTR});
        var consumer = Map.of("java/demo/Use.java", """
                package demo;
                import vendor.circle.R;
                public class Use {
                    public int selected() {
                        switch (demo.app.R.id.screen_title) {
                            case R.id.screen_title: return R.styleable.Circle[R.styleable.Circle_border];
                            default: return -1;
                        }
                    }
                }
                """.getBytes(UTF_8));
        var output = ProjectJavaCompiler.compile(consumer, classes, () -> false);
        assertEquals(Set.of("Ldemo/Use;"), output.keySet());
        var dexInput = new TreeMap<>(output);
        classes.forEach((name, bytes) -> dexInput.put("L" + name.replace('.', '/') + ";", bytes));
        var image = MixedPack.compile(Map.of("main.lua", "return true".getBytes(UTF_8)),
                List.of(), () -> false, null, false, stop -> dexInput, null);
        assertNotNull(image.dex());
        assertTrue(image.dex().length > 0);
    }
}
