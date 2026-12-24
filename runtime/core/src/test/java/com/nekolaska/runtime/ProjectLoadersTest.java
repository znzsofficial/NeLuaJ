package com.nekolaska.runtime;

import org.junit.Test;
import org.luajvm.LuaStandard;
import org.luajvm.bind.JavaLib;
import org.luajvm.core.Globals;
import org.luajvm.core.LuaFunction;
import org.luajvm.core.LuaValue;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

public class ProjectLoadersTest {
    private static final String NAME = "fixture.Widget";

    private static Object check(Globals g, JavaLib.Package pkg, ClassLoader loader) throws Exception {
        var expected = loader.loadClass(NAME);
        var code = """
                local cls = luajava.bindClass('fixture.Widget')
                local obj = luajava.newInstance('fixture.Widget')
                return cls, import('fixture.Widget'), obj
                """;
        var fn = (LuaFunction) g.loadBytes(code.getBytes(StandardCharsets.UTF_8), "@loader.lua", "t", g).arg1();
        var out = g.invoke(fn, LuaValue.NONE);
        assertSame(expected, out.arg(1).touserdata());
        assertSame(out.arg(1), out.arg(2));
        assertSame(out.arg(1), pkg.get("Widget"));
        Object obj = out.arg(3).touserdata();
        assertSame(expected, obj.getClass());
        return obj;
    }

    @Test public void reorderAndRemoveLoadersWithoutRebindingOldObjects() throws Exception {
        var url = Path.of(System.getProperty("fixture.classes")).toUri().toURL();
        var g = LuaStandard.standardGlobalsWithJava();
        try (var first = new URLClassLoader(new URL[]{url}, null);
             var second = new URLClassLoader(new URL[]{url}, null)) {
            var lib = JavaLib.forGlobals(g);
            var pkg = new JavaLib.Package(g, "fixture");
            assertTrue(pkg.get("Widget") instanceof JavaLib.Package);
            var published = new ArrayList<>(List.of(first, second));
            lib.publishClassLoaders(published);
            published.clear();
            Object old = check(g, pkg, first);
            lib.publishClassLoaders(List.of(second, first));
            Object current = check(g, pkg, second);
            assertNotSame(old.getClass(), current.getClass());
            assertSame(first, old.getClass().getClassLoader());
            lib.publishClassLoaders(List.of());
            assertThrows(ClassNotFoundException.class, () -> lib.bindClassForName(g, NAME));
            assertTrue(pkg.get("Widget") instanceof JavaLib.Package);
        } finally {
            g.close();
        }
    }
}
