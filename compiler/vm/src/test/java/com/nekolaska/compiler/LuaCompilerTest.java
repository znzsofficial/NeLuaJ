package com.nekolaska.compiler;

import com.nekolaska.editor.LuaLocalLowering.Dialect;
import com.nekolaska.editor.LuaLocalLowering.Status;
import org.junit.Test;
import org.luajvm.core.LuaError;
import org.luajvm.core.LuaFunction;
import org.luajvm.core.LuaValue;
import org.luajvm.core.Varargs;
import org.luajvm.vm.LuaPlatform;

import java.util.function.Consumer;

import static org.junit.Assert.*;

public class LuaCompilerTest {
    @Test public void fullNamesSurviveAbbreviationAndMatchingSuffixes() {
        String suffix = "nested/".repeat(10) + "😃[entry]:91:.lua";
        for (String name : new String[]{"a".repeat(59), "a".repeat(60), "工程A/" + suffix, "工程B/" + suffix}) {
            for (String broken : new String[]{"local x=)", "local x='unfinished"}) {
                var error = (LuaCompiler.Failure) LuaCompiler.compile(name, "-- header\r\n" + broken, Dialect.STANDARD);
                assertEquals(error.message(), Integer.valueOf(2), error.originalLine());
                assertEquals(error.originalLine(), error.generatedLine());
                assertTrue(error.message(), error.message().startsWith(name + ":2: "));
            }
        }
    }

    private static LuaCompiler.Compiled compile(String source, Dialect dialect) {
        var result = LuaCompiler.compile("sample.lua", source, dialect);
        assertTrue(result.toString(), result instanceof LuaCompiler.Compiled);
        return (LuaCompiler.Compiled) result;
    }

    // Only fixed test inputs. No standard libraries or Java bridge are installed.
    private static void execute(LuaCompiler.Compiled chunk, Consumer<Varargs> verify) {
        var g = LuaPlatform.bareGlobals();
        try {
            var fn = (LuaFunction) g.loadBytes(chunk.bytecode(), "@" + chunk.name(), "b", g).arg1();
            verify.accept(g.invoke(fn, LuaValue.NONE));
        } finally {
            g.close();
        }
    }

    @Test public void nestedClosuresKeepCellsAndLoopBindingsSeparate() {
        var chunk = compile("""
                local n = 1
                local function counter(step)
                    local function tick(limit)
                        while n < limit do
                            if n == 1 then
                                n += step
                            elseif n == 3 then
                                n += 4
                            else
                                n += 1
                            end
                        end
                        return n
                    end
                    return tick
                end
                local run = counter(2)
                run(4)
                local first = n
                do local n = 100 n += 1 end
                local second = run(8)
                return first,second,n
                """, Dialect.LOCAL_PLUS);
        execute(chunk, out -> {
            assertEquals(3, out.narg());
            assertEquals("7", out.arg(1).toJavaString());
            assertEquals("8", out.arg(2).toJavaString());
            assertEquals("8", out.arg(3).toJavaString());
        });
    }

    @Test public void callOrderAndResultAdjustmentSurviveRoundTrip() {
        var chunk = compile("""
                local n=0
                local function nextValue()
                    n += 1
                    return n,42,nil
                end
                local function pack(a,b,c,d)
                    return a,b,c,d
                end
                local a,b,c,d=pack(nextValue(),nextValue())
                local sum=10
                sum += nextValue()
                return a,b,c,d,sum,(nextValue()),nextValue()
                """, Dialect.LOCAL_PLUS);
        execute(chunk, out -> {
            assertEquals(9, out.narg());
            String[] expected = {"1", "2", "42", null, "13", "4", "5", "42", null};
            for (int i = 0; i < expected.length; i++) {
                if (expected[i] == null) assertTrue(out.isnil(i + 1));
                else assertEquals(expected[i], out.arg(i + 1).toJavaString());
            }
        });
    }

    @Test public void recursiveLocalFunctionSeesItsOwnBinding() {
        var chunk = compile("""
                local function factorial(n)
                    if n <= 1 then return 1 end
                    return n * factorial(n-1)
                end
                return factorial(5)
                """, Dialect.LOCAL_PLUS);
        execute(chunk, out -> assertEquals("120", out.arg1().toJavaString()));
    }

    @Test public void expandedLocalSurvivesBinaryRoundTripAndNewState() {
        String source = "-- 😃\r\nlocal n=2 n+=3*4 return n,nil,3,nil";
        var chunk = compile(source, Dialect.LOCAL_PLUS);
        byte[] bytes = chunk.bytecode();
        assertEquals(0x1b, bytes[0]);
        bytes[0] = 0;
        assertEquals(Integer.valueOf(source.indexOf("+=")), chunk.originalOffset(source.indexOf("+=")));
        execute(chunk, out -> {
            assertEquals(4, out.narg());
            assertEquals("14", out.arg(1).toJavaString());
            assertTrue(out.isnil(2));
            assertEquals("3", out.arg(3).toJavaString());
            assertTrue(out.isnil(4));
        });
    }

    @Test public void standardDoesNotReserveExtensionKeywordsOrEnableExtensions() {
        var chunk = compile("local continue=4 return continue", Dialect.STANDARD);
        execute(chunk, out -> assertEquals("4", out.arg1().toJavaString()));
        var error = (LuaCompiler.Failure) LuaCompiler.compile("sample.lua", "local x=2\nx+=1", Dialect.STANDARD);
        assertEquals(LuaCompiler.Stage.TARGET, error.stage());
        assertEquals(error.message(), Integer.valueOf(2), error.originalLine());
        assertEquals(error.originalLine(), error.generatedLine());
    }

    @Test public void strictFailuresNeverFallBackToTheOtherDialect() {
        for (String input : new String[]{"n+=1", "local n=2 n+=(1", "local n=1 n.x+=2", "x[1]+=2"}) {
            var error = (LuaCompiler.Failure) LuaCompiler.compile("sample.lua", input, Dialect.LOCAL_PLUS);
            assertEquals(LuaCompiler.Stage.FRONTEND, error.stage());
            assertNull(error.originalLine());
        }
        for (var dialect : Dialect.values()) {
            var over = (LuaCompiler.Failure) LuaCompiler.compile("sample.lua", " ".repeat(131073), dialect);
            assertEquals(Status.LIMIT, over.status());
            assertTrue(LuaCompiler.compile("sample.lua", "\u001bLua", dialect) instanceof LuaCompiler.Failure);
        }
    }

    @Test public void compilationDoesNotExecuteAndRuntimeLineSurvivesDump() {
        var chunk = compile("-- 中文😃\r\nlocal n=nil\r\nn+=1", Dialect.LOCAL_PLUS);
        var error = assertThrows(LuaError.class, () -> execute(chunk, out -> fail()));
        assertTrue(error.getMessage(), error.getMessage().contains("sample.lua:3:"));
        assertEquals(Integer.valueOf(3), chunk.originalLine(3));
        assertNull(chunk.originalLine(4));
    }
}
