package com.nekolaska.host;

import com.nekolaska.async.TaskScope;
import org.junit.After;
import org.junit.Test;
import org.luajvm.core.Globals;
import org.luajvm.core.LuaError;
import org.luajvm.core.LuaValue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

public class ApplicationPackTest {
    private final Globals g = LuaTaskHost.newState();
    @After public void close() { g.close(); }

    @Test public void byteOffsetsIncludePaddingAndPreserveBinaryValues() {
        var out = g.execute("""
                local bytes = string.pack(">I2i2c4", 258, -4, string.char(255,0))
                local a,b,c,pos = string.unpack(">I2i2c4", bytes)
                return a,b,pos,string.packsize(">I2i2c4"),string.byte(bytes,1,2),string.byte(c,1,4)
                """);
        long[] expected = {258, -4, 9, 8, 1, 255, 0, 0, 0};
        assertEquals(expected.length, out.narg());
        for (int i = 0; i < expected.length; i++) assertEquals(expected[i], out.arg(i + 1).tolong());
    }

    @Test public void workerHasVariableStringsWithoutDynamicCodeLoading() throws Exception {
        var outputs = new LinkedBlockingQueue<TaskScope.Result<Object[]>>();
        try (var host = new LuaTaskHost(1, 0, err -> fail(err.toString()))) {
            host.launch("binary.lua", """
                    local bytes = string.pack("<s2z", "中", "hello")
                    local s, pos = string.unpack("<s2", bytes)
                    local t, nextPos = string.unpack("z", bytes, pos)
                    return s, pos, t, nextPos, string.dump == nil
                    """, 0, (key, reply) -> null, outputs::add);
            var result = outputs.poll(5, TimeUnit.SECONDS);
            assertNotNull(result);
            assertArrayEquals(String.valueOf(result.error), new Object[]{"中", 6L, "hello", 12L, true}, result.value);
        }
    }

    @Test public void formatSizeAndOutputAreCheckedBeforePaddingOrCopying() {
        g.runGuarded(() -> {
            g.set("large", LuaValue.valueOf("a".repeat(1024 * 1024)));
            g.set("fmt", LuaValue.valueOf("x".repeat(4097)));
        });
        for (var expr : new String[]{"pack(fmt)", "unpack(fmt,large)", "packsize(fmt)",
                "pack('c2147483647','')", "pack('c524288c524289','','')", "pack('s4',large)",
                "pack('z',large)", "packsize('s2')", "pack('z',string.char(0))"})
            assertThrows(expr, LuaError.class, () -> g.execute("return string." + expr));
        assertEquals(2147483647L, g.execute("return string.packsize('c2147483647')").arg1().tolong());
        assertEquals(1048576L, g.execute("return #string.pack('c1048576',large)").arg1().tolong());
    }

    @Test public void unpackUsesBoundedWindowsAndRejectsMalformedPrefixesWithoutTruncation() {
        g.runGuarded(() -> g.set("large", LuaValue.valueOf("a".repeat(1024 * 1024) + "\0")));
        for (String args : new String[]{"'z',large", "'c1048577',large", "'B',large,4294967297",
                "'<s8',string.pack('<I8',4294967296)", "'<s8',string.pack('<I8',-1)",
                "'>s4',string.pack('>I4',4294967295)"})
            assertThrows(args, LuaError.class, () -> g.execute("return string.unpack(" + args + ")"));
        var out = g.execute("return string.unpack('B',large,-1)");
        assertEquals(0, out.arg1().tolong());
        assertEquals(1048578, out.arg(2).tolong());
    }
}
