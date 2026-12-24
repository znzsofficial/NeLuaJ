package com.nekolaska.host;

import org.junit.After;
import org.junit.Test;
import org.luajvm.core.Globals;
import org.luajvm.core.LuaValue;
import org.luajvm.core.Varargs;

import static org.junit.Assert.*;

public class LuaJsonTest {
    private final Globals state = LuaTaskHost.newState();

    @After public void close() { state.close(); }

    private Varargs decode(String text) {
        state.runGuarded(() -> state.set("doc", LuaValue.valueOf(text)));
        return state.execute("return json.decode(doc)");
    }

    private static void rejected(Varargs out) {
        assertEquals(2, out.narg());
        assertTrue(out.arg1().isnil());
        assertTrue(out.arg(2).checkJavaString().startsWith("JSON"));
    }

    @Test public void shapesNullAndIntegerPrecisionSurviveRoundTrip() {
        var result = state.execute("""
                local t = json.decode('{"data":[null,false,0,9223372036854775807],"empty":[]}')
                return json.encode(t.data), t.data[1] == json.null, json.encode(t.empty),
                       json.encode({}), json.encode(json.array()), json.encode(json.null),
                       json.encode({3, false}), json.encode(json.decode('-4.25e-1'))
                """);
        assertEquals("[null,false,0,9223372036854775807]", result.arg1().checkJavaString());
        assertTrue(result.arg(2).checkboolean());
        assertEquals("[]", result.arg(3).checkJavaString());
        assertEquals("{}", result.arg(4).checkJavaString());
        assertEquals("[]", result.arg(5).checkJavaString());
        assertEquals("null", result.arg(6).checkJavaString());
        assertEquals("[3,false]", result.arg(7).checkJavaString());
        assertEquals("-0.425", result.arg(8).checkJavaString());
    }

    @Test public void strictUnicodeAndEscapes() {
        String expected = "中😃\0\n\"\\";
        assertEquals(expected, decode("\"中\\ud83d\\ude03\\u0000\\n\\\"\\\\\"").arg1().checkJavaString());
        state.runGuarded(() -> state.set("s", LuaValue.valueOf(expected)));
        assertEquals(expected, state.execute("return json.decode(json.encode(s))").arg1().checkJavaString());
        state.runGuarded(() -> state.set("bad", LuaValue.valueOf(new byte[]{34, (byte) 0xff, 34})));
        rejected(state.execute("return json.decode(bad)"));
        rejected(state.execute("return json.encode(bad)"));
    }

    @Test public void failedReadIsRecoverableAndRejectsDuplicateKeys() {
        for (String bad : new String[]{"", "nil", "+1", "01", "1.", "1e", "NaN", "1e500", "9223372036854775808",
                "false 0", "{x:1}", "{\"a\":null,\"\\u0061\":false}", "[0,]", "{\"a\":2,}",
                "\"\\uDE00\"", "\"\\uD83D\"", "\"\\uD83D!\"", "\"\\x01\"", "\"\n\""})
            rejected(decode(bad));
        assertTrue(decode(" \ntrue\r\t").arg1().checkboolean());
    }

    @Test public void rejectsSparseMixedCyclicAndUnsupportedValuesButAllowsSharing() {
        for (String expression : new String[]{"{[2]=2}", "{1,[4]=3}", "{1,x=false}", "{[false]=1}",
                "function() end", "1/0", "0/0"})
            rejected(state.execute("return json.encode(" + expression + ")"));
        rejected(state.execute("local t={} t.child=t return json.encode(t)"));
        assertEquals("[[1],[1]]", state.execute("local t={1} return json.encode({t,t})").arg1().checkJavaString());
    }

    @Test public void countsInputOutputDepthAndNodes() {
        String max = "\"ab" + "中".repeat((256 * 1024 - 4) / 3) + "\"";
        assertEquals(max, "\"" + decode(max).arg1().checkJavaString() + "\"");
        rejected(decode(max + " "));
        state.runGuarded(() -> state.set("s", LuaValue.valueOf("\n".repeat(50000))));
        rejected(state.execute("return json.encode(s)"));
        String depth = "[".repeat(64) + "]".repeat(64);
        assertTrue(decode(depth).arg1().istable());
        rejected(decode("[" + depth + "]"));
        rejected(decode("[" + "0,".repeat(16383) + "0]"));
        rejected(state.execute("local t={} for i=1,64 do t={t} end return json.encode(t)"));
    }
}
