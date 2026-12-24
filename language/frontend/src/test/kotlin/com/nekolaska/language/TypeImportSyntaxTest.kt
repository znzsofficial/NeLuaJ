package com.nekolaska.language

import com.nekolaska.editor.LuaAstParser
import org.junit.Assert.*
import org.junit.Test

class TypeImportSyntaxTest {
    private fun valid(source: String): ModernLua.Result {
        val result = ModernLua.analyze(source)
        assertTrue(result.issues.toString(), result.issues.isEmpty())
        assertEquals(source.length, result.editorText.length)
        assertNotNull(result.text, LuaAstParser.parse(LuaLexer.tokenize(result.text)))
        return result
    }

    private fun reject(source: String): ModernLua.Issue {
        val result = ModernLua.analyze(source)
        assertNull(source, result.parsed)
        assertEquals(source, result.text)
        assertEquals(source, result.editorText)
        assertTrue(result.shapes.isEmpty() && result.annotations.isEmpty())
        return result.issues.single().also { assertTrue(it.offset in 0..source.length) }
    }

    @Test fun importsKeepOriginalTokensAndOnlyShapesBindLocalReferences() {
        val source = "import type \"ui.cards.Row\" as Item\r\nimport type 'labels.Label'\r\n" +
            "type Hidden = {}\r\nexport type Page = { rows: Item[], title: Label, next: Page?, h: Hidden }\r\n" +
            "local x: Page = value"
        val result = valid(source)
        val parsed = result.parsed!!
        assertEquals(mapOf("Item" to ModernLua.TypeImport("ui.cards", "Row", 4, 2),
            "Label" to ModernLua.TypeImport("labels", "Label", 7, 7)), parsed.typeImports)
        assertEquals(setOf("Page"), parsed.exportedTypes)
        assertEquals(setOf("Hidden", "Page"), parsed.shapeNames.keys)
        assertEquals(parsed.shapeNames.keys, result.shapes.keys)
        assertEquals("Item[]", result.shapes.getValue("Page")["rows"])
        val names = mutableMapOf<String, Int?>()
        parsed.visitAnnotationNames { index, shape -> names[parsed.tokens[index].text] = shape }
        assertEquals(mapOf<String, Int?>("Item" to null, "Label" to null) + parsed.shapeNames, names)
        for ((name, id) in parsed.shapeNames) assertEquals(source.indexOf("$name ="), parsed.tokens[id].start)
    }

    @Test fun declarationsLeaveStatementBoundariesWithoutRuntimeImports() {
        val source = "run()\r\nimport -- 😀\r\n type 'cards.Row' as Item\r\n" +
            "export --[[comment]] type Page = {\r\n row: Item }\r\n(f)()"
        val result = valid(source)
        assertEquals(result.text, result.editorText)
        assertEquals("run();;(f)()", result.text.filterNot { it.isWhitespace() })
        for (i in source.indices) {
            if (source[i] in "\r\n") assertEquals(source[i], result.text[i])
            assertEquals(i, result.originalOffset(i))
        }
        val parsed = result.parsed!!
        assertEquals(2, parsed.tree.statements.size)
        assertTrue(ApplicationModules.imports(parsed).isEmpty())
        assertTrue(ApplicationModules.imports(result.text)!!.isEmpty())
        assertTrue(valid("import type 'cards.Row' export type Page = {}").parsed!!.tree.statements.isEmpty())
    }

    @Test fun contextualNamesAndJavaImportsRemainUsable() {
        val source = "import type 'cards.Row' import 'java.util.Date' as Clock\n" +
            "local export = type\nexport(Clock)\nreturn require('cards')"
        val result = valid(source)
        assertTrue(result.text.contains("local Clock = java.bind("))
        assertFalse(result.text.contains("cards.Row"))
        assertEquals("cards", ApplicationModules.imports(result.parsed!!).single().module)
        assertEquals(source.indexOf("require"), result.originalOffset(result.text.indexOf("require")))
    }

    @Test fun onlyCanonicalProjectNamesAndSimpleQuotedTypesAreAccepted() {
        for (module in listOf("init", "cards", "ui._cards2", "x".repeat(236)))
            assertEquals(module, valid("import type '$module.Row'").parsed!!.typeImports.getValue("Row").module)
        for (path in listOf("Row", ".Row", "cards.", "cards..Row", "cards/child.Row", "cards.init.Row",
                "bad-name.Row", "2cards.Row", "cards.*", "cards.2Row", "cards.end", "cards.行", "cards\\046Row",
                "x".repeat(237) + ".Row")) {
            val source = "import type '$path'"
            assertEquals(source.indexOf('\''), reject(source).offset)
        }
    }

    @Test fun incompleteNestedAndConflictingDeclarationsAreAtomicFailures() {
        for (source in listOf("import type", "import type cards.Row", "import type [[cards.Row]]",
                "import type 'cards.Row' as", "export type", "export type Row =", "export type Row = {a: Int, a: Int}",
                "do import type 'cards.Row' end", "function f() export type Row = {} end",
                "import type 'cards.Row' as Int", "import type 'cards.String'", "export type Number = {}",
                "import type 'cards.Row' import type 'other.Row'", "import 'pkg.Row' import type 'cards.Row'",
                "export type Row = {} import 'pkg.Data' as Row")) reject(source)
        for (source in listOf("import type 'cards.Row' as Item\ntype Item = {}",
                "export type Item = {}\nimport type 'cards.Row' as Item",
                "type Item = {}\nexport type Item = {}"))
            assertEquals(source.lastIndexOf("Item"), reject(source).offset)
    }
}
