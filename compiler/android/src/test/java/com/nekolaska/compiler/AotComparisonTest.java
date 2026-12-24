package com.nekolaska.compiler;

import com.nekolaska.config.ModuleSelection;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;

public class AotComparisonTest {
    @Rule public TemporaryFolder dir = new TemporaryFolder();
    private static final Map<String, byte[]> LOOP = Map.of("main.lua", """
            local function inc(x) return x+1 end
            return function(n) local s=0 for i=1,n do s=s+inc(i) end return s end
            """.getBytes(UTF_8));

    @Test public void comparisonIsExplicitAndCannotSilentlyFallBack() {
        assertThrows(CancellationException.class,
                () -> PhoneBuild.compileComparison(dir.getRoot(), LOOP, "group", () -> true));
        assertThrows(IOException.class, () -> PhoneBuild.compileComparison(dir.getRoot(),
                Map.of("main.lua", "return 42".getBytes(UTF_8)), "group", () -> false));
        if (!PhoneBuild.hasD8()) {
            assertThrows(IOException.class, () -> PhoneBuild.compileComparison(dir.getRoot(), LOOP, "leaf", () -> false));
        } else {
            assertThrows(IllegalArgumentException.class,
                    () -> PhoneBuild.compileComparison(dir.getRoot(), LOOP, "invalid", () -> false));
        }
    }

    @Test public void shadowCannotChangeTheImageOrCacheIdentity() throws Exception {
        if (!PhoneBuild.hasD8()) return;
        var automatic = ModuleSelection.forPage(false, false, List.of());
        var normal = PhoneBuild.compile(dir.getRoot(), LOOP, automatic, () -> false);
        var shadow = PhoneBuild.compileComparison(dir.getRoot(), LOOP, "shadow", () -> false);
        assertEquals(normal.codeSha256(), shadow.codeSha256());
        assertFalse(normal.report().contains("SHADOW"));
        assertTrue(normal.report(), normal.report().contains("Lua AOT 覆盖 1/1 个模块\n整模块 0\n部分模块 1"));
        assertFalse(normal.report().contains("\u00b7"));
        assertTrue(normal.report(), normal.report().contains("提取 2 个函数"));
        assertTrue(normal.report(), normal.report().contains("运行收益未知"));
        assertFalse(shadow.report().contains("Lua AOT 覆盖"));
        assertTrue(shadow.report(), shadow.report().contains("SHADOW  main.lua · GROUP"));
        var leaf = PhoneBuild.compileComparison(dir.getRoot(), LOOP, "leaf", () -> false);
        var group = PhoneBuild.compileComparison(dir.getRoot(), LOOP, "group", () -> false);
        assertNotEquals(leaf.codeSha256(), group.codeSha256());
        assertNotNull(group.dex());
        assertTrue(group.report().contains("D8_us="));
        assertTrue(group.assets().containsKey("assets/main.luac"));
        assertTrue(new String(group.assets().get("assets/modules.list"), UTF_8).startsWith("main.lua\t+"));
    }
}
