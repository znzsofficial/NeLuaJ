package com.nekolaska.compiler;

import com.nekolaska.config.ModuleSelection;
import com.nekolaska.config.ProjectClasses;
import com.nekolaska.rules.DrawViewContract;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import static java.nio.charset.StandardCharsets.*;
import static org.junit.Assert.*;

public class DrawViewTest {
    @Rule public TemporaryFolder dir = new TemporaryFolder();
    private static final String HEADER = "--@preview-view demo.MeterView extends android.view.View onDraw(android.graphics.Canvas)";
    private static final ModuleSelection OWNER = ModuleSelection.forPage(true, true, List.of());
    private static final byte[] ENTRY = (HEADER + "\nimport \"demo.MeterView\"\nreturn 1").getBytes(UTF_8);

    @Test public void exactSdkSignatureAndProjectOwnership() {
        assertNull(DrawViewContract.declaration("-- comment\n" + HEADER, false, false));
        assertEquals("demo.MeterView", DrawViewContract.declaration("\ufeff" + HEADER + "\r\n", true, true));
        for (String invalid : List.of(HEADER.replace("android.view.View", "android.widget.Button"),
                HEADER.replace("onDraw", "getClass"), HEADER.replace("Canvas", "Paint"),
                HEADER.replace("demo.", "android."), HEADER.replace("demo.", "../"), HEADER + "\n" + HEADER))
            assertThrows(IllegalArgumentException.class, () -> DrawViewContract.declaration(invalid, true, true));
    }

    @Test public void rejectBeforeCompilation() {
        var input = Map.of("main.lua", ENTRY);
        for (var mode : List.of(ModuleSelection.VM, ModuleSelection.forPage(false, false, List.of()), OWNER)) {
            var error = assertThrows(IOException.class, () -> PhoneBuild.compile(dir.getRoot(), input,
                    mode, !mode.owner, () -> false));
            assertTrue(error.getMessage(), error.getMessage().contains("main.lua:1: "));
            assertTrue(error.getMessage().contains("trustedJava"));
        }
        var duplicate = Map.of("main.lua", ENTRY, "java/demo/MeterView.java", new byte[0]);
        var error = assertThrows(IOException.class, () -> PhoneBuild.compile(dir.getRoot(), duplicate,
                OWNER, true, () -> false));
        assertTrue(error.getMessage(), error.getMessage().contains("重名"));
    }

    @Test public void embeddedAndExportHaveSameDexAndVmEntry() throws Exception {
        Path project = Path.of("../../tests/runtime/pipeline/ProbeDraw");
        var input = Map.of("main.lua", Files.readAllBytes(project.resolve("main.lua")),
                "nelua.json", Files.readAllBytes(project.resolve("nelua.json")));
        if (!PhoneBuild.hasD8()) {
            var error = assertThrows(IOException.class, () -> PhoneBuild.compile(dir.getRoot(), input, OWNER, true, () -> false));
            assertTrue(error.getMessage().contains("D8"));
            return;
        }
        assertArrayEquals(DrawViewEmitter.emit("demo.MeterView"), DrawViewEmitter.emit("demo.MeterView"));
        var linked = PhoneBuild.compileLinked(dir.getRoot(), input, OWNER, true, () -> false, "com.example.probedraw", files -> null);
        var exported = PhoneBuild.compileExport(dir.getRoot(), input, OWNER, true, () -> false, "com.example.probedraw", files -> null);
        assertArrayEquals(linked.dex(), exported.dex());
        assertEquals(linked.codeSha256(), exported.codeSha256());
        for (var image : List.of(linked, exported)) {
            assertEquals(Set.of("demo.MeterView"), ProjectClasses.read(new ByteArrayInputStream(
                    image.assets().get("assets/nelua.classes"))));
            assertTrue(image.assets().containsKey("assets/main.luac"));
            assertTrue(new String(image.dex(), ISO_8859_1).contains("Ldemo/MeterView;"));
            assertEquals(0, image.metrics().whole());
        }
        var plain = PhoneBuild.compile(dir.getRoot(), Map.of("main.lua", "return 1".getBytes(UTF_8)), OWNER, true, () -> false);
        assertNull(plain.dex());
        assertFalse(plain.assets().containsKey("assets/nelua.classes"));
    }
}
