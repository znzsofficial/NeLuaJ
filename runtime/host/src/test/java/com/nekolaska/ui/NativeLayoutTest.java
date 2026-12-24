package com.nekolaska.ui;

import android.widget.Button;
import com.nekolaska.layout.LayoutClass;
import com.nekolaska.layout.LayoutSpec;
import com.nekolaska.layout.RuntimeProfile;
import com.nekolaska.runtime.PageJavaContext;
import org.junit.Test;
import org.luajvm.bind.Coercion;
import org.luajvm.core.*;
import org.luajvm.vm.LuaPlatform;

import java.util.ArrayList;

import static org.junit.Assert.*;

public class NativeLayoutTest {
    private static final ClassLoader LOADER = NativeLayoutTest.class.getClassLoader();
    private static final PageClasses LITE = PageClasses.platform(RuntimeProfile.LITE, LOADER);

    @Test public void onlyNativeSnapshotsAdmitRealClassesAndNoCallbacksEnterTheTree() {
        var g = LuaPlatform.bareGlobals();
        try (var context = PageJavaContext.synchronous(LOADER, call -> g.withExecutionLock(call::get))) {
            context.install(g);
            g.runGuarded(() -> g.set("Button", Coercion.toLua(g, Button.class)));
            var source = g.execute("""
                    function tap(v) v.alpha = 0.75 end
                    return { Button, alpha=0.5, onClick=tap, layout_width="48dp" }
                    """).arg1().checktable();
            g.runGuarded(() -> {
                assertThrows(IllegalArgumentException.class, () -> LayoutTable.snapshot(source));
                var factory = new NativeLayout<>(LITE, Button.class, String.class, g);
                var snapshot = LayoutTable.snapshot(source, factory);
                assertEquals(LayoutClass.resolve("android.widget.Button"), snapshot.get(1));
                assertEquals(new LayoutClass.Event(0), snapshot.get("onClick"));
                var node = LayoutSpec.parse(snapshot);
                assertEquals(48, node.get("width"));
                var button = factory.apply(node, "owner");
                assertEquals("owner", button.context);
                assertNull(button.click);
                factory.bind();
                assertEquals(0.5f, button.alpha, 0f);
                assertTrue(PageJavaContext.owns(g, g.get("tap")));
                button.click.onClick(button);
                assertEquals(0.75f, button.alpha, 0f);
                factory.rollback(new IllegalStateException());
                assertNull(button.click);
                assertFalse(PageJavaContext.owns(g, g.get("tap")));
            });
        } finally { g.close(); }
    }

    private static final class Async extends LuaFunction implements PageJavaContext.AsyncHandler {
        @Override public Varargs call(Varargs args) { throw new AssertionError("must dispatch to owner"); }
    }

    @Test public void asyncEventUsesPageDispatcherAndDetachesOnClose() {
        var g = LuaPlatform.bareGlobals();
        var events = new ArrayList<PageJavaContext.Event>();
        try {
            try (var context = PageJavaContext.synchronous(LOADER, call -> g.withExecutionLock(call::get),
                    error -> fail(error.toString()), events::add)) {
                context.install(g);
                g.runGuarded(() -> {
                    var source = new LuaTable(g);
                    source.rawset(LuaValue.valueOf(1), Coercion.toLua(g, Button.class));
                    source.set("onClick", new Async());
                    var factory = new NativeLayout<>(LITE, Button.class, String.class, g);
                    var button = factory.apply(LayoutSpec.parse(LayoutTable.snapshot(source, factory)), "page");
                    factory.bind();
                    button.click.onClick(button);
                    assertEquals(1, events.size());
                    assertSame(button, events.getFirst().arguments()[0]);
                });
            }
            assertTrue(events.getFirst().detached());
        } finally { g.close(); }
    }

    @Test public void sameNameFromAnotherLoaderDoesNotMatchThePage() throws Exception {
        var foreign = new ClassLoader(LOADER) {
            Class<?> duplicate() throws java.io.IOException {
                try (var stream = Button.class.getResourceAsStream("Button.class")) {
                    byte[] bytes = java.util.Objects.requireNonNull(stream).readAllBytes();
                    return defineClass(Button.class.getName(), bytes, 0, bytes.length);
                }
            }
        }.duplicate();
        var allowed = NativeWidget.request(LITE, Button.class.getName());
        assertNotSame(Button.class, foreign);
        assertEquals(Button.class.getName(), foreign.getName());
        assertThrows(IllegalArgumentException.class, () -> allowed.constructor(LOADER, Object.class, String.class, foreign));
    }

    @Test public void rejectUntrustedInvalidOrMisspelledClassesAndProperties() {
        var g = LuaPlatform.bareGlobals();
        try {
            var factory = new NativeLayout<>(LITE, Button.class, String.class, g);
            assertThrows(SecurityException.class,
                    () -> new NativeLayout<>(null, Button.class, String.class, g).describe(Button.class));
            assertThrows(IllegalArgumentException.class, () -> factory.describe(String.class));
            assertThrows(IllegalArgumentException.class, () -> factory.describe(NativeLayoutTest.class));
            g.runGuarded(() -> g.set("Button", Coercion.toLua(g, Button.class)));
            var bad = g.execute("return { Button, onClik=function() end }").arg1().checktable();
            var plain = g.execute("return { 'Button', onClick=function() end }").arg1().checktable();
            g.runGuarded(() -> {
                assertThrows(IllegalArgumentException.class, () -> LayoutTable.snapshot(plain, factory));
                var node = LayoutSpec.parse(LayoutTable.snapshot(bad, factory));
                assertThrows(IllegalArgumentException.class, () -> factory.apply(node, "page"));
            });
        } finally { g.close(); }
    }
}
