package com.nekolaska.language;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

public class RunDiagnosticTest {
    @Test public void javaFramesAreResolvedOnlyAgainstTheLaunchInventory() {
        var cause = new IllegalArgumentException("bad argument");
        cause.setStackTrace(new StackTraceElement[]{
            new StackTraceElement("vendor.Lib", "call", "Lib.java", 4),
            new StackTraceElement("demo.Api$Nested", "lookup", "Api.java", 12)});
        var error = new RuntimeException("main.lua:7: failed\n  resumed from main.lua:6", cause);
        error.setStackTrace(new StackTraceElement[0]);
        var data = new HashMap<String,String>();
        RunDiagnostic.from(error).write(data::put);
        var reply = RunDiagnostic.read(data::get);
        String path = "java/demo/Api.java";
        var hit = reply.forSources(Map.of(path, 12));
        assertEquals(path, hit.module());
        assertEquals(12, hit.line());
        assertEquals(error.getMessage(), hit.message());
        assertEquals("main.lua", reply.forSources(Map.of(path, 11)).module());
        data.put("nelua.javaFrames", "java/../Api.java:1\n" + path + ":0");
        assertEquals("main.lua", RunDiagnostic.read(data::get).forSources(Map.of(path, 12)).module());
        data.put("nelua.diagnostic", "future");
        assertNull(RunDiagnostic.read(data::get).forSources(Map.of(path, 12)).module());
    }

    @Test public void hostWrappersPreserveNestedVmOriginsAndPreferTypedFailures() {
        var vm = new IllegalStateException("lib/logic.lua:27: missing value");
        var wrapped = new RuntimeException("page failed", vm);
        assertEquals("lib/logic.lua", RunDiagnostic.from(wrapped).module());
        assertEquals(27, RunDiagnostic.from(wrapped).line());
        var typed = RunDiagnostic.failure("lib/data.lua", 3, "bad syntax");
        assertEquals("lib/data.lua", RunDiagnostic.from(new IOException("main.lua:2: failed", typed)).module());
        assertNull(RunDiagnostic.from(new IOException("failed", new IOException("inner main.lua:3: invalid"))).module());
    }
    @Test public void javaPathAndColumnSurviveIpcButArbitraryPathsCannotNavigate() {
        var path = "java/demo/Greeting.java";
        var failure = RunDiagnostic.failure(path, 4, 29, "unknown method");
        var fields = new HashMap<String, String>();
        RunDiagnostic.from(new IOException("wrapper", failure)).write(fields::put);
        var result = RunDiagnostic.read(fields::get);
        assertEquals(path, result.module());
        assertEquals(4, result.line());
        assertEquals(29, result.column());
        assertEquals(29, RunDiagnostic.from(result.message()).column());
        for (String column : new String[]{"-1", "131074", "999999999", "0"}) {
            fields.put("nelua.column", column);
            assertNull(RunDiagnostic.read(fields::get).module());
        }
        assertNull(RunDiagnostic.from("java/../Secret.java:4:29: bad").module());
        assertNull(RunDiagnostic.from("assets/demo/Greeting.java:4:29: bad").module());
    }

    @Test public void sourceLocationSurvivesWrappingAndLegacyReadersStillGetText() {
        var cause = new IllegalArgumentException("unsupported");
        var failure = RunDiagnostic.failure("res/layout/detail.lua", 9, "不支持的表达式", cause);
        assertSame(cause, failure.getCause());
        var fields = new HashMap<String, String>();
        RunDiagnostic.from(new IOException("wrapper", failure)).write(fields::put);
        assertEquals("res/layout/detail.lua:9: 不支持的表达式", fields.get("error"));
        fields.put("error", "main.lua:2: misleading message");
        var diagnostic = RunDiagnostic.read(fields::get);
        assertEquals("res/layout/detail.lua", diagnostic.module());
        assertEquals(9, diagnostic.line());
        assertEquals(fields.get("error"), diagnostic.message());
    }

    @Test public void malformedStructuredDataDoesNotRestoreALegacyTarget() {
        var fields = new HashMap<String, String>();
        RunDiagnostic.from("main.lua:1: fail").write(fields::put);
        for (String line : new String[]{null, "", "0", "-4", "1.5", "131074", "99999999999"}) {
            fields.put("nelua.line", line);
            assertNull(RunDiagnostic.read(fields::get).module());
        }
        fields.put("nelua.line", "1");
        fields.put("nelua.module", "../main.lua");
        assertNull(RunDiagnostic.read(fields::get).module());
        fields.put("nelua.module", "main.lua");
        fields.put("nelua.diagnostic", "future");
        assertNull(RunDiagnostic.read(fields::get).module());
        fields.remove("nelua.diagnostic");
        assertNull(RunDiagnostic.read(fields::get).module());
    }

    @Test public void legacyTextRequiresAnAnchoredLuaModuleAndValidLine() {
        var old = RunDiagnostic.read(Map.of("error", "@lib/a.lua:27: error")::get);
        assertEquals("lib/a.lua", old.module());
        assertEquals(27, old.line());
        for (String text : new String[]{"wrapped main.lua:1: fail", "error\nmain.lua:1: fail",
                "C:/main.lua:1: fail", "main.lua:1", "main.lua:01: fail", "../x.lua:2: fail",
                "main.lua:131074: fail", "main.lua:99999999999: fail", "legacy.luac:1: fail"}) {
            assertNull(text, RunDiagnostic.from(text).module());
        }
    }

    @Test public void payloadIsBoundedWithoutSplittingSupplementaryCharacters() {
        String prefix = "x".repeat(2047);
        assertEquals(prefix, RunDiagnostic.from(prefix + "😀").message());
        assertEquals("IOException", RunDiagnostic.from(new IOException()).message());
        assertEquals("NeLua error", RunDiagnostic.read(key -> null).message());
    }
}
