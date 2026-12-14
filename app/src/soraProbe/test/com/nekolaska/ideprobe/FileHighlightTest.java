package com.nekolaska.ideprobe;

import com.nekolaska.editor.LuaHighlight;
import org.junit.Test;
import java.util.Random;

import static org.junit.Assert.*;

public class FileHighlightTest {
    @Test public void pathsUseOnlyFinalSuffix() {
        assertEquals("kts", FileHighlight.extension("/app.xml/Build.Gradle.KTS"));
        assertEquals("ini", FileHighlight.extension("SETTINGS.INI"));
        for (String name : new String[]{"", "/dir.json/nofile", ".hidden", "a.lua.bak", "x.", "s.txt", "a.class"})
            assertEquals("", FileHighlight.extension(name));
        assertNull(LuaStyles.build("", "return 1", () -> false));
        assertEquals(LuaHighlight.scan("return 1", () -> false),
                FileHighlight.scan("aly", "return 1", () -> false));
    }

    @Test public void commentsFollowTheBoundLanguage() {
        for (String ext : new String[]{"lua", "aly"}) assertEquals("lua", FileHighlight.blockComment(ext));
        for (String ext : new String[]{"jsonc", "kt", "js", "css", "cpp"}) assertEquals("c", FileHighlight.blockComment(ext));
        for (String ext : new String[]{"xml", "html", "md"}) assertEquals("xml", FileHighlight.blockComment(ext));
        for (String ext : new String[]{"json", "sh", "toml", "txt", ""}) assertEquals("", FileHighlight.blockComment(ext));
    }

    @Test public void budgetsDropPartialStyles() {
        String text = "1,".repeat(LuaHighlight.MAX_TOKENS / 2);
        assertEquals(LuaHighlight.MAX_TOKENS, FileHighlight.scan("json", text, () -> false).size());
        assertNull(LuaStyles.build("json", text + "0", () -> false));
        String full = "# " + "a".repeat(LuaHighlight.MAX_UNITS - 2);
        assertFalse(FileHighlight.scan("md", full, () -> false).isEmpty());
        assertTrue(FileHighlight.scan("md", full + "a", () -> false).isEmpty());
        assertTrue(FileHighlight.scan("kt", "val a = 2", () -> true).isEmpty());
        assertTrue(FileHighlight.scan("js", "let a = 1;\0", () -> false).isEmpty());
    }

    @Test public void partialEditsPreserveLineAndCharacterBoundaries() {
        String[] parts = {"😀", "A", "中文", "=", "1", "\\", " ", "\n", "\r\n", "\r", "{\"", "'",
                ">", "<a", "&", "#", "<!--", "-", ".", ":", "!", "$", "/*", "//", "\u0060", "]", "["};
        Random r = new Random(1214);
        for (String ext : ("java kt kts gradle groovy js ts css c h cpp hpp sh bat html htm xml svg md markdown "
                + "json jsonc properties toml ini cfg yaml yml").split(" ")) {
            assertEquals(ext, FileHighlight.extension("test." + ext));
            for (int pass = 0; pass < 30; pass++) {
                StringBuilder input = new StringBuilder();
                for (int i = 0; i < 48; i++) input.append(parts[r.nextInt(parts.length)]);
                String text = input.toString();
                var styles = LuaStyles.build(ext, text, () -> false);
                if (styles != null) assertEquals(text.split("\\r\\n|\\r|\\n", -1).length,
                        styles.getSpans().getLineCount());
            }
        }
    }
}
