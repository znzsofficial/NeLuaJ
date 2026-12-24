package com.nekolaska.compiler;

import com.nekolaska.config.ModuleSelection;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.util.List;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;

public class PhoneVmReuseTest {
    @Rule public TemporaryFolder privateDir = new TemporaryFolder();

    @Test public void repeatedActionsReuseVmBytesWithoutChangingUserDigest() throws Exception {
        var source = Map.of("main.lua", "return require('data')".getBytes(UTF_8),
                "data.lua", "return 703".getBytes(UTF_8));
        var auto = ModuleSelection.forPage(false, false, List.of());
        var first = PhoneBuild.compile(privateDir.getRoot(), source, auto, () -> false);
        var second = PhoneBuild.compile(privateDir.getRoot(), source, auto, () -> false);
        assertEquals(first.codeSha256(), second.codeSha256());
        assertArrayEquals(first.dex(), second.dex());
        if (PhoneBuild.hasD8()) {
            assertNotNull(second.dex());
            assertTrue(second.report(), second.report().contains("VM 复用 1（仅省发射）"));
            var manual = ModuleSelection.forPage(false, true, List.of("data.lua"));
            var explicit = PhoneBuild.compile(privateDir.getRoot(), source, manual, () -> false);
            assertTrue(explicit.report(), explicit.report().contains("VM 复用 1（省绑定与发射）"));
            assertEquals(second.codeSha256(), explicit.codeSha256());
        } else {
            assertNull(second.dex());
            assertTrue(second.report(), second.report().contains("VM 编译 0，复用 2"));
        }
    }
}
