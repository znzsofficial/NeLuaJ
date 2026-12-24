package com.nekolaska.compiler;

import com.nekolaska.modules.ModuleBundle;
import org.junit.Test;
import org.luajvm.core.*;
import org.luajvm.vm.LuaPlatform;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import static org.junit.Assert.*;

public class DynamicClassLocationTest {
    @Test public void packagedModuleKeepsInnermostLocationAfterRequireReturns() throws Exception {
        String source = "-- 😀\r\nlocal function fail(x)\r\nreturn x+1\r\nend\r\nreturn function() return fail(nil) end";
        var compiled = PhoneClassCompiler.compile("main.lua", source);
        var name = compiled.binaryName();
        var loader = new ClassLoader(getClass().getClassLoader()) {
            @Override protected Class<?> findClass(String requested) throws ClassNotFoundException {
                if (!requested.equals(name)) return super.findClass(requested);
                byte[] bytes = compiled.bytecode();
                return defineClass(name, bytes, 0, bytes.length);
            }
        };
        String index = "main.lua\t" + name.substring(name.lastIndexOf('.') + 1) + "\n";
        var modules = ModuleBundle.packaged(path -> new ByteArrayInputStream(index.getBytes(StandardCharsets.US_ASCII)), loader);
        var g = LuaPlatform.bareGlobals();
        try {
            modules.install(g);
            var exported = g.execute("return require 'main'").arg1().checkfunction();
            var failure = assertThrows(LuaError.class, () -> g.invoke(exported, LuaValue.NONE));
            assertTrue(failure.getMessage(), failure.getMessage().startsWith("main.lua:3: "));
        } finally { g.close(); }
    }

    @Test public void annotationPreservesErrorObjectAndExistingVmLocations() {
        var object = new LuaTable();
        var error = new LuaError(object);
        assertSame(error, error.withSourceIfMissing("test.lua", 8));
        assertSame(object, error.getMessageObject());
        var located = new LuaError("other.lua:13: failure");
        assertEquals("other.lua:13: failure", located.withSourceIfMissing("test.lua", 8).getMessage());
        var plain = new LuaError("user", 0);
        assertEquals("user", plain.withSourceIfMissing("test.lua", 8).getMessage());
    }

    @Test public void rejectedExpressionReportsOwnLineInsideNestedMethod() {
        String source = "return function()\n return (\n  await('tick')\n ) end";
        var failure = assertThrows(IllegalArgumentException.class, () -> PhoneClassCompiler.compile("counter.lua", source));
        assertTrue(failure.getMessage(), failure.getMessage().startsWith("counter.lua:3: "));
    }
}
