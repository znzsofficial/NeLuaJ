package com.nekolaska.ui;

import com.nekolaska.config.ProjectClasses;
import com.nekolaska.layout.RuntimeProfile;
import com.nekolaska.modules.ModuleBundle;
import com.nekolaska.runtime.PageJavaContext;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.luajvm.core.LuaError;
import org.luajvm.vm.LuaPlatform;

import javax.tools.ToolProvider;
import java.io.ByteArrayInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.util.Set;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;

public class PageClassesTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void inventoryIsExactAndBounded() throws Exception {
        var bytes = ProjectClasses.encode(Set.of("Ldemo/Outer$Inner;", "Ldemo/Greeting;"));
        assertEquals("demo.Greeting\ndemo.Outer$Inner\n", new String(bytes, UTF_8));
        assertEquals(Set.of("demo.Greeting", "demo.Outer$Inner"), ProjectClasses.read(new ByteArrayInputStream(bytes)));
        for (String bad : new String[]{"", "demo.Test", "demo.A\ndemo.A\n", "demo.T\r\n", "demo.*\n",
                "demo/Bad\n", "android.view.View\n", "com.nekolaska.generated.Chunk\n", "org.luajvm.vm.LuaCall\n",
                "demo.测试\n", "demo." + "T".repeat(236) + "\n"})
            assertThrows(IOException.class, () -> ProjectClasses.read(new ByteArrayInputStream(bad.getBytes(UTF_8))));
        var many = new StringBuilder();
        for (int i = 0; i <= ProjectClasses.MAX_CLASSES; i++) many.append("demo.X").append(i).append('\n');
        assertThrows(IOException.class, () -> ProjectClasses.read(new ByteArrayInputStream(many.toString().getBytes(UTF_8))));
        assertThrows(IOException.class, () -> ProjectClasses.encode(Set.of("Ldemo.Greeting;")));
    }

    private static ModuleBundle.Assets inventory() throws IOException {
        var bytes = ProjectClasses.encode(Set.of("Ldemo/Greeting;"));
        return path -> {
            if (!ProjectClasses.ASSET.equals(path)) throw new FileNotFoundException(path);
            return new ByteArrayInputStream(bytes);
        };
    }

    @Test public void lambdaHelpersNeedAnOwnerAndAreNeverImportable() throws Exception {
        String helper = "demo.Owner$$ExternalSyntheticLambda0";
        assertFalse(ProjectClasses.accepts(helper));
        for (String bad : new String[]{helper + "\n", "demo.Other\n" + helper + "\n",
                "demo.Owner\n" + helper + "x\n", "demo.Owner\ndemo.Owner$$ExternalSyntheticLambda\n"}) {
            assertThrows(IOException.class, () -> ProjectClasses.read(new ByteArrayInputStream(bad.getBytes(UTF_8))));
        }
        byte[] bytes = ProjectClasses.encode(Set.of("Ldemo/Owner;", "Ldemo/Owner$$ExternalSyntheticLambda0;"));
        var dir = temp.newFolder().toPath();
        var file = dir.resolve("Owner.java");
        Files.writeString(file, "package demo; public class Owner {} class Owner$$ExternalSyntheticLambda0 {}");
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, "-proc:none",
                "-d", dir.toString(), file.toString()));
        try (var loader = new URLClassLoader(new URL[]{dir.toUri().toURL()}, getClass().getClassLoader())) {
            var page = PageClasses.compiled(RuntimeProfile.LITE, loader, path -> new ByteArrayInputStream(bytes), true);
            assertTrue(page.owns("demo.Owner"));
            assertFalse(page.owns(helper));
            assertFalse(page.allows(helper));
            var child = new URLClassLoader(new URL[]{dir.toUri().toURL()}, loader) {
                @Override public Class<?> loadClass(String name) throws ClassNotFoundException {
                    return name.equals("demo.Owner") ? findClass(name) : super.loadClass(name);
                }
            };
            try (child) {
                var collision = assertThrows(IOException.class, () -> PageClasses.compiled(RuntimeProfile.LITE,
                        child, path -> new ByteArrayInputStream(bytes), true));
                assertTrue(collision.getMessage(), collision.getMessage().contains(helper));
            }
        }
    }

    @Test public void absentAndUntrustedAssetsDoNotPublishNames() throws Exception {
        var profile = RuntimeProfile.LITE;
        var loader = getClass().getClassLoader();
        var empty = PageClasses.compiled(profile, null, path -> { throw new FileNotFoundException(path); }, true);
        assertTrue(empty.allows("android.view.View"));
        assertFalse(empty.allows("demo.Greeting"));
        assertNull(NativeWidget.inflate(empty, "android.view.View", Object.class, String.class, "", String.class, ""));
        assertThrows(IOException.class, () -> PageClasses.compiled(profile, loader, inventory(), false));
        assertThrows(IOException.class, () -> PageClasses.compiled(profile, null, inventory(), true));
        assertThrows(IOException.class, () -> PageClasses.compiled(profile, loader, inventory(), true));
    }

    @Test public void bridgeAndWidgetSeeTheSameSessionAndRejectParentCollisions() throws Exception {
        for (String revision : new String[]{"before", "after"}) {
            var dir = temp.newFolder(revision).toPath();
            var source = dir.resolve("Greeting.java");
            Files.writeString(source, """
                    package demo;
                    public class Greeting {
                        public String rendered;
                        public Greeting(String context) {}
                        public Greeting(String context, Integer attributes) {
                            rendered = text() + context + attributes;
                        }
                        public static String text() { return "%s"; }
                    }
                    """.formatted(revision));
            assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, "-proc:none",
                    "-d", dir.toString(), source.toString()));
            try (var loader = new URLClassLoader(new URL[]{dir.toUri().toURL()}, getClass().getClassLoader())) {
                var classes = PageClasses.compiled(RuntimeProfile.LITE, loader, inventory(), true);
                assertThrows(IOException.class, () -> PageClasses.compiled(RuntimeProfile.LITE,
                        new ClassLoader(loader) {}, inventory(), true));
                var widget = NativeWidget.request(classes, "demo.Greeting");
                assertSame(loader, widget.create(loader, Object.class, String.class, "").getClass().getClassLoader());
                assertThrows(IllegalArgumentException.class, () -> NativeWidget.request(classes, "demo.Other"));
                // The next iteration has the same XML tag and a different loader.
                var xml = NativeWidget.inflate(classes, "demo.Greeting", Object.class, String.class, "-theme-", Integer.class, 7);
                assertSame(loader, xml.getClass().getClassLoader());
                assertEquals(revision + "-theme-7", xml.getClass().getField("rendered").get(xml));
                assertNull(NativeWidget.inflate(classes, "demo.Other", Object.class, String.class, "", Integer.class, 7));
                assertThrows(IllegalArgumentException.class, () -> NativeWidget.inflate(classes, "demo.Greeting",
                        Object.class, String.class, "", Number.class, 7));
                assertThrows(IllegalArgumentException.class, () -> NativeWidget.inflate(classes, "demo.Greeting",
                        Runnable.class, String.class, "", Integer.class, 7));
                var g = LuaPlatform.bareGlobals();
                var context = new PageJavaContext(loader, event -> fail());
                try {
                    g.runGuarded(() -> { context.install(g); classes.install(g); });
                    assertEquals(revision, g.execute("return java.bind('demo.Greeting').text()").arg1().checkJavaString());
                    assertThrows(LuaError.class, () -> g.execute("return java.bind('demo.Other')"));
                } finally {
                    g.runGuarded(context::close);
                    g.close();
                }
            }
        }
    }
}
