package com.nekolaska.ideprobe;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class WorkbenchIndentTest {
    private static boolean enter(String ext, String line) {
        return WorkbenchIndent.increase(ext, line, "");
    }

    @Test public void luaHeadersAndConstructorsAddOneLevel() {
        for (String line : new String[]{
                "  if ready then  -- 😀", "elseif a == 'end' then", "else", "do", "repeat",
                "while ok do", "for i=1,10 do", "local function run(x, y)", "function obj:open(...)",
                "local view(items)", "return {load = function()", "items = {", "print(",
                "try", "catch(err)", "finally", "switch mode", "case 1", "default"})
            assertTrue(line, enter("lua", line));
        assertTrue(WorkbenchIndent.increase("aly", "  { TextView, {", "   \t"));
    }

    @Test public void luaJBranchHeadersAndBareCatch() {
        for (String line : new String[]{
                "switch EditorUtil.save()", "case \"same\"", "case true", "catch -- ignored",
                "switch state.mode", "case 2, Tasks.load()", "case 'it\\'s', false -- ok",
                "case [=[--]=]", "local value = when state", "local Tasks = when Tasks.load()",
                "result = when mode", "return when mode"})
            assertTrue(line, enter("lua", line));
        for (String line : new String[]{
                "case \"same\" save()", "case true return false", "case 'open", "case 'escaped\\'",
                "case [=[unfinished", "case 1,", "case 2, Tasks.load() end", "switch x case true",
                "switch f() run()", "catch handle()", "obj.catch", "local value = when mode end",
                "local x = 'switch a'", "-- case true", "local f = Tasks.load()"})
            assertFalse(line, enter("lua", line));
    }

    @Test public void luaIgnoresStringsCommentsAndCompletedStatements() {
        for (String line : new String[]{
                "-- if x then", "--[=[function foo()", "local text = [=[{", "local s = 'then",
                "print('function foo()')", "print(42) -- do", "if ready then work() end",
                "function f() return g()", "local result = f()", "obj:run()", "end", "until done",
                "return {}", "obj.then", "for i = 1,", "if x then --[[unfinished"})
            assertFalse(line, enter("lua", line));
    }

    @Test public void dataAndCodeOnlyUseVisibleOpenDelimiters() {
        for (String ext : new String[]{"json", "jsonc"}) {
            assertTrue(enter(ext, "  \"中文😀\": ["));
            assertFalse(enter(ext, "  \"open\": \"["));
            assertFalse(enter(ext, "  \"closed\": []"));
        }
        assertTrue(enter("jsonc", "{ // settings"));
        assertFalse(enter("jsonc", "// ["));
        for (String ext : new String[]{"java", "kt", "kts", "gradle", "groovy", "js", "ts", "c", "cpp", "h", "hpp"}) {
            assertTrue(ext, enter(ext, "if (a) { // body"));
            assertFalse(ext, enter(ext, "if (a) {}"));
            assertFalse(ext, enter(ext, "foo(); // {"));
            assertFalse(ext, enter(ext, "a = \"{"));
            assertFalse(ext, enter(ext, "/* {"));
            assertFalse(ext, enter(ext, "{ /* not closed"));
        }
        assertFalse(enter("js", "let a = \"x\"; unstyled"));
        assertFalse(enter("js", "const f = () => { go"));
        assertTrue(enter("css", "body {"));
    }

    @Test public void multilineStylesPreventSpuriousIndentationInsideText() {
        String text = "--[=[\r\nif ready then\r\n]=]\nlocal s = [[\nfunction hello()\n]]\nif ready then\nend";
        var styles = LuaStyles.build("lua", text, () -> false);
        assertTrue(WorkbenchIndent.startsInText(styles, 1));
        assertTrue(WorkbenchIndent.startsInText(styles, 4));
        assertFalse(WorkbenchIndent.startsInText(styles, 6));
        assertFalse(WorkbenchIndent.startsInText(null, 0));
        assertFalse(WorkbenchIndent.startsInText(styles, 15));
        var code = LuaStyles.build("kt", "/*\nclass Example {\n*/\nclass Real {", () -> false);
        assertTrue(WorkbenchIndent.startsInText(code, 1));
        assertFalse(WorkbenchIndent.startsInText(code, 3));
    }

    @Test public void skipSplitsUnknownFilesAndLongLines() {
        assertFalse(WorkbenchIndent.increase("lua", "if enabled then ", "end"));
        assertFalse(WorkbenchIndent.increase("json", "[", " ]"));
        assertFalse(WorkbenchIndent.increase("kt", "if (x) {", "run()"));
        for (String ext : new String[]{"", "md", "xml", "sh", "txt"})
            assertFalse(enter(ext, "{"));
        String line = " ".repeat(WorkbenchIndent.MAX_UNITS - 1) + "{";
        assertTrue(enter("lua", line));
        assertFalse(enter("lua", " " + line));
        assertFalse(WorkbenchIndent.increase("lua", line, " "));
        assertFalse(enter("lua", "if ok then\r\n{"));
    }
}
