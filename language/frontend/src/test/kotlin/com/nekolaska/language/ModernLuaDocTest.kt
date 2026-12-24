package com.nekolaska.language

import org.junit.Assert.*
import org.junit.Test

class ModernLuaDocTest {
    @Test fun shadowedHintsKeepTheirSpellingAndUtf16Offsets() {
        val source = "-- 🌙\r\n---@type Integer\r\nlocal item = get()\r\ndo\r\n" +
            "  ---@type string\r\n  local item = get()\r\n  print(item)\r\nend\r\nreturn item"
        val result = NeLuaSource.analyze(source)
        assertTrue(result.issues.toString(), result.issues.isEmpty())
        val model = requireNotNull(result.semanticModel)
        fun check(use: Int, declaration: Int, spelling: String) {
            val symbol = requireNotNull(model.symbolAt(use))
            assertEquals(declaration until declaration + 4, symbol.declaration)
            assertEquals(SemanticModel.Origin.DOC, symbol.origin)
            assertEquals(spelling, symbol.displayType)
        }
        check(source.indexOf("item)"), source.lastIndexOf("item ="), "string")
        check(source.lastIndexOf("item"), source.indexOf("item ="), "Integer")
    }

    @Test fun typedParametersAfterNestedDefaultsKeepTheirOwnContracts() {
        val source = "-- 🐾\r\n---@param value integer\r\n---@return string\r\n" +
            "local f = function(cb = function(value) return value end, value: String = 'ok'): Int return 1 end"
        val result = NeLuaSource.analyze(source)
        val conflicts = result.issues.filter { "LuaDoc" in it.message }
        assertEquals(result.issues.toString(), listOf(source.indexOf("value: String"), source.indexOf("): Int")),
            conflicts.map { it.offset }.sorted())
    }

    @Test fun interpolatedDefaultDoesNotSplitTheParameterList() {
        val source = "---@param count integer\r\n" +
            "local function f(label = $\"🌙 {get()}\", count: String = 'ok') return count end"
        val result = NeLuaSource.analyze(source)
        val issue = result.issues.single()
        assertTrue(issue.message, "LuaDoc" in issue.message)
        assertEquals(source.indexOf("count:"), issue.offset)
    }

    @Test fun opaqueTextAndHiddenCommentsCannotDeclareClassesOrInvalidateRealDocs() {
        val source = "type Row = { id: Int }\n" +
            "local a = '---@class Row'\nlocal b = [=[\n---@class Row\n]=]\n" +
            "--[==[\n---@class Row\n]==]\n" +
            "local c = $\"🐾 {\n---@class Row\n lookup(\"x\") }\"\n" +
            "local function f(x = (\n---@class Row\n 1)) return x end\n" +
            "---@type integer\nlocal count: String = 'ok'"
        val result = NeLuaSource.analyze(source)
        val issue = result.issues.single()
        assertTrue(issue.message, "LuaDoc" in issue.message)
        assertEquals(source.indexOf("count:"), issue.offset)
    }

    @Test fun blankLinesAndInterveningDeclarationsBreakAssociation() {
        val source = "---@type string\n\nlocal a: Int = 1\n" +
            "---@type string\ntype Row = { id: Int }\nlocal b: Int = 2\n" +
            "local c = 3 ---@type string\nlocal d: Int = 4"
        val result = NeLuaSource.analyze(source)
        assertTrue(result.issues.toString(), result.issues.isEmpty())
    }

    @Test fun invalidLegacyTokenSpellingStillDiscardsPartialDocs() {
        val source = "---@param x integer\nlocal function f(x) return x end"
        val tokens = LuaLexer.tokenize(source)
        val id = tokens.indexOfFirst { it.text == "x" }
        assertEquals("integer", LuaTypeHints(source, tokens).typeOf(id))
        assertNull(LuaTypeHints(source.replace("return x", "return y"), tokens).typeOf(id))
    }
}
