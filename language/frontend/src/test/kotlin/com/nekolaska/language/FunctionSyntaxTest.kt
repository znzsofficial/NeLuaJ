package com.nekolaska.language

import com.nekolaska.editor.LuaAstParser
import org.junit.Assert.*
import org.junit.Test

class FunctionSyntaxTest {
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
        assertTrue(result.annotations.isEmpty() && result.shapes.isEmpty())
        assertEquals(source, result.text)
        assertEquals(source, result.editorText)
        return result.issues.single().also { assertTrue(it.offset in 0..source.length) }
    }

    @Test fun returnListsKeepArityAndTheParameterClosingOffset() {
        for (type in listOf("Int", "()", "(nil)", "(Int)", "(Int,String?)", "(Int)->(Int)",
                "((Int)->(Int),()->(),nil)", "(Int,String?)->(Boolean,Int)?[]")) {
            val source = "local function f(cb: () -> ()): $type\r\n  return cb()\r\nend"
            val result = valid(source)
            assertEquals("()->()", result.annotations.single().type)
            assertEquals(mapOf(source.indexOf("):") to type), result.parsed!!.returnTypes)
            assertEquals(result.text, result.editorText)
            assertEquals("localfunctionf(cb)\r\nreturncb()\r\nend", result.text.replace(" ", ""))
            assertNull(LuaAstParser.parse(LuaLexer.tokenize(source)))
        }
    }

    @Test fun nestedNamesOnlyVisitTypeTokensAndBindSimpleShapes() {
        val source = "type Row = { run: ( Row ) -> (pkg.Row, Row?) }\r\n" +
            "local f: Map<String, (Row, -- 😀 input\r\n () -> ()) -> (Row[]) ? [ ] > = handlers\r\n" +
            "local function read(): (Row, (Row)->(Row)) return Row, f end"
        val result = valid(source)
        assertEquals("(Row)->(pkg.Row,Row?)", result.shapes["Row"]!!["run"])
        assertEquals("Map<String,(Row,()->())->(Row[])?[]>", result.annotations.single().type)
        val parsed = result.parsed!!
        val names = mutableMapOf<Int, Int?>()
        parsed.visitAnnotationNames { index, shape -> names[parsed.tokens[index].start] = shape }
        val shape = parsed.shapeNames.getValue("Row")
        val expected = Regex("Row|pkg|Map|String").findAll(source.substringBefore("return"))
            .drop(1).associate { match ->
                val at = match.range.first
                at to shape.takeIf { match.value == "Row" && source[at - 1] != '.' }
            }
        assertEquals(expected, names)
        for (marker in listOf("-- 😀 input", "= handlers", "return Row"))
            assertEquals(source.indexOf(marker), result.text.indexOf(marker))
        for (i in source.indices) {
            if (source[i] in "\r\n") assertEquals(source[i], result.text[i])
            assertEquals(i, result.originalOffset(i))
        }
    }

    @Test fun annotatedArrowParametersAndDefaultsKeepExpressionOffsets() {
        val source = "local apply: ((Int)->(Int))->(Int) = (cb: (Int)->(Int) = x => x) => cb(42)"
        val result = valid(source)
        assertEquals(listOf("((Int)->(Int))->(Int)", "(Int)->(Int)"), result.annotations.map { it.type })
        assertTrue(result.parsed!!.returnTypes.isEmpty())
        assertFalse(result.text.contains("->"))
        assertEquals(source.indexOf("cb(42)"), result.originalOffset(result.text.indexOf("cb(42)")))
    }

    @Test fun tokenRangesStopBeforeDefaultsAndBody() {
        val source = "local function f(cb:(Int)->(Int)?=fallback): (Int,()->()) return cb(1),noop end"
        val tokens = LuaLexer.tokenize(source, modern = true)
        val syntax = LuaAstParser.ModernSyntax()
        assertNull(LuaAstParser.parseModern(tokens, syntax))
        fun spelling(range: IntRange) = range.joinToString("") { tokens[it].text }
        val param = syntax.annotations.single()
        val returns = syntax.returns.single()
        assertEquals("cb:(Int)->(Int)?", spelling(param))
        assertEquals("=", tokens[param.last + 1].text)
        assertEquals("):(Int,()->())", spelling(returns))
        assertEquals("return", tokens[returns.last + 1].text)
    }

    @Test fun incompleteSignaturesAndMisplacedTuplesAreAtomicFailures() {
        for (type in listOf("(", "()", "(Int)", "(Int,String)", "(Int,", "(Int,)->()", "(,Int)->()",
                "(Int)->", "()->Int", "()->(", "()->(Int,)", "()->(Int", "()->((Int))", "((Int))->()",
                "(Int)=>()", "()->()??", "()->(Int)[", "Map<K,(Int)>", "Map<()->()?,V>"))
            reject("local prior: Int = 1\nlocal f: $type")
        for (type in listOf("(Int,)", "(Int)[]", "(Int)?", "((Int))", "(Int)->Int", "(Int, String"))
            reject("local function f(): $type end")
        reject("type Row = { cb: (Int) }")
        reject("local function f(cb: ()) end")
        val source = "local f: (Int)->String"
        assertEquals(source.indexOf("String"), reject(source).offset)
    }

    @Test fun inputOutputAndContainerBranchesShareTheDepthLimit() {
        val depth = LuaAstParser.MAX_DEPTH
        val full = "()->(".repeat(depth) + "Int" + ")".repeat(depth)
        valid("local f: $full")
        for (type in listOf("($full)->()", "()->($full)", "$full[]", "Map<String,$full>"))
            assertTrue(reject("local f: $type").message.contains("嵌套"))
        reject("local function f(): ($full) end")
        valid("local f: (Int${"[]".repeat(depth - 1)},String)->(Map<K,V>)")
    }
}
