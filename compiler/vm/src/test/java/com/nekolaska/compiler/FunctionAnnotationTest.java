package com.nekolaska.compiler;

import com.nekolaska.editor.LuaLocalLowering;
import org.junit.Test;
import org.luajvm.lib.ApplicationLibraries;

import static org.junit.Assert.*;

public class FunctionAnnotationTest {
    private static void compare(String source) {
        String plain = source.replace(": (Int)->(String,Int?)", "")
                .replace(": (String,Int?)", "").replace(": ()", "")
                .replace(": (nil)", "").replace(": (Int)", "").replace(": Int", "");
        assertNotEquals(source, plain);
        BackendParity.compareWithHost("mixed.lua", source,
                g -> g.runGuarded(() -> ApplicationLibraries.installPage(g)),
                (g, name, code) -> BackendParity.DIRECT.run(g, name, plain),
                BackendParity.DIRECT,
                (g, name, code) -> new DynamicClassTest.Loader().run(g, code));
    }

    @Test public void callbackAndReturnErasureKeepsLinesAndUtf16Offsets() {
        String source = """
                -- 😀
                local function apply(cb: (Int)->(String,Int?), value: Int): (String,Int?)
                    return cb(value)
                end
                return apply
                """.replace("\n", "\r\n");
        var result = LuaLocalLowering.INSTANCE.lower(source, LuaLocalLowering.Dialect.APPLICATION);
        assertEquals(String.valueOf(result.getIssue()), LuaLocalLowering.Status.OK, result.getStatus());
        String code = result.getCode();
        assertNotNull(code);
        assertFalse(code, code.contains(":") || code.contains("->") || code.contains("Int") || code.contains("String"));
        for (String token : new String[]{"value", "cb(value)", "return apply"}) {
            int offset = code.indexOf(token);
            assertTrue(code, offset >= 0);
            assertEquals(token, Integer.valueOf(source.indexOf(token)), result.originalOffset(offset));
        }
        assertEquals(4, code.substring(0, code.indexOf("return apply")).chars().filter(c -> c == '\n').count());
        assertEquals(Integer.valueOf(5), result.originalLine(5));
    }

    @Test public void emptyReturnAndOneNilStayDistinctThroughTailCalls() {
        compare("""
                local function empty(): () return end
                local function nothing(): () return empty() end
                local function oneNil(): (nil) return nil end
                local function adjusted(): (nil) return (empty()) end
                assert(select('#', nothing()) == 0)
                assert(select('#', oneNil()) == 1 and oneNil() == nil)
                assert(select('#', adjusted()) == 1 and adjusted() == nil)
                return oneNil(), nothing()
                """);
    }

    @Test public void callbackTailCallExpandsBothResultsWithDefaultArgument() {
        compare("""
                --!nelua
                local function pair(n: Int): (String,Int?)
                    if n == 7 then return 'missing', nil end
                    return 'found', n
                end
                local function apply(cb: (Int)->(String,Int?), n: Int = 7): (String,Int?)
                    return cb(n)
                end
                local label, value = apply(pair, 8)
                assert(label == 'found' and value == 8)
                assert(select('#', (apply(pair, 8))) == 1)
                assert(select('#', apply(pair)) == 2)
                local missing, tail = apply(pair)
                assert(missing == 'missing' and tail == nil)
                return apply(pair)
                """);
    }

    @Test public void openTailAfterPrefixPreservesTrailingNil() {
        compare("""
                local function relay(...) return ... end
                local function pair(...): (String,Int?)
                    return 'prefix', relay(...)
                end
                assert(select('#', pair(nil)) == 2)
                local label, value = pair(42)
                assert(label == 'prefix' and value == 42)
                return pair(nil)
                """);
    }

    @Test public void legacySingleAnnotationKeepsExtraResultsUntilParenthesized() {
        compare("""
                local function legacy(): Int return 11, 12, nil end
                local function first(): (Int) return (legacy()) end
                assert(select('#', legacy()) == 3)
                assert(select('#', first()) == 1 and first() == 11)
                local a, b, c = legacy()
                assert(a == 11 and b == 12 and c == nil)
                return first(), legacy()
                """);
    }
}
