package org.luaj;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.junit.Before;
import org.junit.Test;
import org.luaj.compiler.DumpState;
import org.luaj.compiler.LuaC;
import org.luaj.lib.ResourceFinder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class LuaResourceLoaderTest {
    private final Globals globals = new Globals();

    @Before
    public void installCompiler() {
        LoadState.install(globals);
        LuaC.install(globals);
    }

    @Test
    public void loadfileClosesTheStreamBeforeTheChunkRuns() {
        TrackingStream stream = new TrackingStream("return marker");
        setResource(stream);
        globals.set("marker", LuaValue.valueOf(17));

        LuaValue chunk = globals.loadfile("default.lua");

        assertEquals(1, stream.closeCount);
        assertEquals(17, chunk.call().checkint());
    }

    @Test
    public void loadfileWithEnvironmentClosesABinaryChunkStream() {
        ByteArrayOutputStream bytecode = new ByteArrayOutputStream();
        DumpState.dump(globals.load("return marker", "@explicit.luac").checkclosure().c, bytecode, true);
        TrackingStream stream = new TrackingStream(bytecode.toByteArray());
        setResource(stream);
        LuaTable environment = new LuaTable();
        environment.set("marker", LuaValue.valueOf(23));

        LuaValue chunk = globals.loadfile("explicit.luac", environment);

        assertEquals(1, stream.closeCount);
        assertEquals(23, chunk.call().checkint());
    }

    @Test
    public void loadfileWithSyntaxErrorClosesTheStreamAndKeepsTheDiagnostic() {
        TrackingStream stream = new TrackingStream("local =") {
            @Override public void close() throws IOException {
                super.close();
                throw new IOException("close failed");
            }
        };
        setResource(stream);

        LuaError error = assertThrows(LuaError.class, () -> globals.loadfile("broken.lua"));

        assertTrue(error.getMessage(), error.getMessage().startsWith("load broken.lua:"));
        assertTrue(error.getMessage(), error.getMessage().contains("1: syntax error:"));
        assertEquals(1, stream.closeCount);
    }

    @Test
    public void directLoadLeavesCallerStreamsOpen() {
        TrackingStream valid = new TrackingStream("return 3");
        TrackingStream invalid = new TrackingStream("local =");

        assertEquals(3, globals.load(valid, "@caller.lua", "t", globals).call().checkint());
        assertThrows(LuaError.class, () -> globals.load(invalid, "@caller.lua", "t", globals));

        assertEquals(0, valid.closeCount);
        assertEquals(0, invalid.closeCount);
    }

    private void setResource(InputStream stream) {
        globals.m = new ResourceFinder() {
            @Override public String findFile(String name) { return name; }
            @Override public InputStream findResource(String name) { return stream; }
        };
    }

    private static class TrackingStream extends ByteArrayInputStream {
        private int closeCount;

        TrackingStream(String source) {
            this(source.getBytes(StandardCharsets.UTF_8));
        }

        TrackingStream(byte[] source) {
            super(source);
        }

        @Override public void close() throws IOException {
            closeCount++;
            super.close();
        }
    }
}
