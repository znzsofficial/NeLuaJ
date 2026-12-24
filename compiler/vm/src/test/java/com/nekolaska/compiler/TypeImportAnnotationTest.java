package com.nekolaska.compiler;

import com.nekolaska.editor.LuaLocalLowering;
import org.junit.Test;

import static org.junit.Assert.*;

public class TypeImportAnnotationTest {
    @Test public void erasedDeclarationsKeepOriginalLinesAndUtf16Columns() {
        String source = """
                -- 😀
                import type "cards.Row" as Item
                export type Box = { item: Item }
                local label = '😀'; local item: Item = {title=label}
                local box: Box = {item=item}
                return box.item.title
                """.replace("\n", "\r\n");
        var result = LuaLocalLowering.INSTANCE.lower(source, LuaLocalLowering.Dialect.APPLICATION);
        assertEquals(String.valueOf(result.getIssue()), LuaLocalLowering.Status.OK, result.getStatus());
        String code = result.getCode();
        assertNotNull(code);
        for (String erased : new String[]{"import", "export", "cards", "require", "Item", "Box"})
            assertFalse(code, code.contains(erased));
        String[] tokens = {"title=label", "item=item", "return box"};
        for (int i = 0; i < tokens.length; i++) {
            String token = tokens[i];
            int offset = code.indexOf(token);
            assertTrue(code, offset >= 0);
            int line = 1 + (int) code.substring(0, offset).chars().filter(c -> c == '\n').count();
            assertEquals(Integer.valueOf(4 + i), result.originalLine(line));
            Integer original = result.originalOffset(offset);
            assertEquals(token, Integer.valueOf(source.indexOf(token)), original);
            int column = original - source.lastIndexOf('\n', original);
            assertEquals(token, source.lines().toList().get(line - 1).indexOf(token) + 1, column);
        }
    }

    @Test public void compiledImportsNeverLoadModulesOrBindRuntimeNames() {
        for (String type : new String[]{"Item", "Row"}) {
            String alias = type.equals("Row") ? "" : " as Item";
            String source = "--!nelua\nlocal " + type + "=42\nimport type \"cards.Row\"" + alias + "\n" +
                    "local card: " + type + " = {id=37}\n" +
                    "return card.id, " + type + ", nil";
            BackendParity.compareWithHost("mixed.lua", source,
                    g -> g.execute("function require(name) local unexpected=nil; unexpected() end"),
                    (g, name, code) -> BackendParity.DIRECT.run(g, name, "return 37, 42, nil"),
                    BackendParity.DIRECT,
                    (g, name, code) -> new DynamicClassTest.Loader().run(g, code));
        }
    }

    @Test public void exportedTypeLeavesOnlyTheExplicitReturnValues() {
        String source = "local Row=nil\nexport type Row = { id: Int }\nlocal row: Row = {id=19}\nreturn row.id, Row";
        BackendParity.compare("mixed.lua", source,
                (g, name, code) -> BackendParity.DIRECT.run(g, name, "return 19, nil"),
                BackendParity.DIRECT,
                (g, name, code) -> new DynamicClassTest.Loader().run(g, code));
    }
}
