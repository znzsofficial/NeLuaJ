package com.nekolaska.compiler;

import com.nekolaska.language.PhoneBundle;
import com.nekolaska.modules.ModuleBundle;
import org.junit.Test;
import org.luajvm.core.Varargs;
import org.luajvm.vm.LuaPlatform;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;
import static org.objectweb.asm.Opcodes.*;

public class ModuleInlineTest {
    private static final String API = "local inc=require('lib.inc') return function(x) return inc(x) end";
    private static final String INC = "return function(x) return x+1 end";
    private static final String CALL = "local f=require('main') return f(41)";

    private static final class Build extends ClassLoader implements PhoneBundle.ClassEmitter {
        final Map<String, byte[]> sources, assets;
        final Map<String, PhoneClassCompiler.Compiled> code = new HashMap<>();
        Map<String, ModuleLeaf> exports;

        Build(String api, String provider) throws IOException {
            super(ModuleInlineTest.class.getClassLoader());
            sources = Map.of("main.lua", "return require('api')".getBytes(UTF_8),
                    "api.lua", api.getBytes(UTF_8), "lib/inc/init.lua", provider.getBytes(UTF_8));
            assets = PhoneBundle.compileAuto(sources, this, () -> false, AutoClassPolicy::rejection,
                    (path, reason) -> { if (!path.equals("main.lua")) assertNull(path, reason); });
        }

        @Override public void link(Map<String, CompilerInput.Locals> providers) {
            exports = ModuleLeaf.exports(providers);
        }

        @Override public String emit(String path, CompilerInput.Locals input) {
            var result = PhoneClassCompiler.emit(path, input, exports);
            code.put(path, result);
            byte[] bytes = result.bytecode();
            return defineClass(result.binaryName(), bytes, 0, bytes.length).getSimpleName();
        }

        Varargs run(String script, boolean vm) throws IOException {
            var files = vm ? PhoneBundle.compileDirect(sources) : assets;
            var bundle = ModuleBundle.packaged(path -> new ByteArrayInputStream(files.get("assets/" + path)), this);
            var globals = LuaPlatform.bareGlobals();
            try {
                bundle.install(globals);
                return globals.execute(script);
            } finally { globals.close(); }
        }

        void compare(String script) throws IOException {
            var expected = run(script, true);
            var actual = run(script, false);
            assertEquals(expected.narg(), actual.narg());
            for (int i = 1; i <= actual.narg(); i++) {
                assertEquals(expected.arg(i).getClass(), actual.arg(i).getClass());
                assertEquals(expected.arg(i), actual.arg(i));
            }
        }
    }

    @Test public void callerContainsGuardedArithmeticAndChangesWithProvider() throws IOException {
        var first = new Build(API, INC);
        byte[] caller = first.code.get("api.lua").bytecode();
        String expected = first.code.get("lib/inc/init.lua").binaryName().replace('.', '/');
        var seen = new boolean[3];
        new ClassReader(caller).accept(new ClassVisitor(ASM9) {
            @Override public MethodVisitor visitMethod(int flags, String name, String type, String signature, String[] ex) {
                return new MethodVisitor(ASM9) {
                    @Override public void visitTypeInsn(int op, String type) {
                        if (op == INSTANCEOF && expected.equals(type)) seen[0] = true;
                    }
                    @Override public void visitInsn(int op) {
                        if (op == LADD) seen[1] = true;
                        if (op == DADD) seen[2] = true;
                    }
                };
            }
        }, ClassReader.SKIP_FRAMES | ClassReader.SKIP_DEBUG);
        assertTrue(seen[0] && seen[1] && seen[2]);
        assertEquals(42L, first.run(CALL, false).arg1().tolong());
        var edited = new Build(API, INC.replace("+1", "+2"));
        assertFalse(Arrays.equals(caller, edited.code.get("api.lua").bytecode()));
        assertEquals(43L, edited.run(CALL, false).arg1().tolong());
        first.compare("local f=require('main') return f(0x7fffffffffffffff), f(2.25)");
    }

    @Test public void mutableModuleCacheAndReboundCalleeUseTheActualFunctionOnce() throws IOException {
        var build = new Build(API, INC);
        build.compare("""
                local calls = 0
                package.loaded['lib.inc'] = function(x) calls=calls+1 return calls,x,nil,99 end
                local f = require('main')
                return f(42)
                """);
        var rebound = new Build("""
                local inc = require('lib.inc')
                return function(change)
                    local function input() inc=change return 1,2,nil end
                    local first=inc(input())
                    return first,inc(input())
                end
                """, INC);
        rebound.compare("local f=require('main') return f(function(...) return ... end)");
    }

    @Test public void capturedAndMultiClosureProvidersNeverQualify() throws IOException {
        for (String provider : new String[]{
                "local bias=1 return function(x) return x+bias end",
                "local function other(x) return x+2 end return function(x) return x+1 end",
                "return function(x) return x+1,nil end"}) {
            var build = new Build(API, provider);
            assertFalse(build.exports.containsKey("lib.inc"));
            build.compare(CALL);
        }
    }
}
