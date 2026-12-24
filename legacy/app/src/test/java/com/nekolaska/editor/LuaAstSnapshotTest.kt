package com.nekolaska.editor

import com.nekolaska.layout.LayoutSource
import com.nekolaska.layout.LayoutSource.Token
import com.nekolaska.editor.LuaAst.*
import org.junit.Assert.*
import org.junit.Test

class LuaAstSnapshotTest {
    private fun strict(text: String) = checkNotNull(LuaAstSnapshot.read(LuaBufferTokens.read(text))) { text }

    private fun evidence(tokens: List<Token>, block: Block): List<String> {
        val names = mutableListOf<String>()
        val index = LuaAstIndex(block)
        for (item in block.statements) names.add("${item.javaClass.simpleName}:${item.start}..${item.stop}")
        LuaAstBindings.visit(tokens, block) { i, id, captured ->
            names.add("$i=$id:$captured:${index.role(i)}")
        }
        return names
    }

    @Test fun shareUnaffectedStatementsAndRebindAgainstNewSource() {
        val source = "local x=0; local y=x; print(y); return x"
        val first = strict(source)
        assertSame(first, strict(source))
        val edited = strict(source.replace("y=x", "z=x"))
        val before = first.tree.statements
        val after = edited.tree.statements
        assertSame(before.first(), after.first())
        assertNotSame(before[1], after[1])
        assertSame(before[2], after[2])
        val spaced = "-- 😀\r\n" + source.replace("y=x", "z=x")
        val shifted = strict(spaced)
        assertSame(edited.tree, shifted.tree)
        val spans = LuaHighlight.scanWithScopes(spaced) { false }
        assertEquals(-1, spans.single { it.start == spaced.indexOf("y)") }.binding)
        assertEquals(spaced.indexOf("x"), spans.single { it.start == spaced.lastIndexOf("x") }.binding)
    }

    @Test fun incrementallyParsedEditsMatchFullParse() {
        val base = "local x=2; local v=x<<2; print(v); return x"
        for (change in listOf("local v=x < <2", "local v=x<<3", "local v=x", "x=1; local v=3",
                "return x", "local v=", "local v=f(", "local v=lambda a -> x", "if x then f() end",
                "local x=x", "local v={key=x}", "local v=x; do", "local v=1 --[[ skip ]]")) {
            val old = strict(base)
            val source = base.replace("local v=x<<2", change)
            val tokens = LuaBufferTokens.read(source)
            val fresh = LuaAstParser.parse(tokens)
            val incremental = LuaAstSnapshot.read(tokens)
            assertEquals(source, fresh == null, incremental == null)
            if (fresh != null) {
                assertEquals(source, evidence(tokens, fresh), evidence(tokens, incremental!!.tree))
                assertSame(source, old.tree.statements.first(), incremental.tree.statements.first())
            }
        }
    }

    @Test fun keywordBoundariesPermitEditsInSemicolonFreeCode() {
        val head = "local x=1\nlocal y=x\n"
        val first = strict(head + "return x")
        val next = strict(head + "return y+1")
        assertSame(first.tree.statements[0], next.tree.statements[0])
        assertSame(first.tree.statements[1], next.tree.statements[1])
        assertNotSame(first.tree.statements.last(), next.tree.statements.last())
        val before = strict("local x=f\nprint(x)")
        val after = strict("local x=f\n(x)")
        assertNotSame(before.tree.statements.first(), after.tree.statements.single())
        assertTrue((after.tree.statements.single() as Local).values.single() is Call)
    }

    @Test fun incompleteTreesNeverReachStrictConsumers() {
        val text = "local t={a=1}; print(t."
        val tokens = LuaBufferTokens.read(text)
        val snapshot = LuaAstSnapshot.read(tokens, completion = true)!!
        assertTrue(snapshot.incomplete)
        assertFalse(snapshot.visitNames { _, _, _ -> fail("partial tree published a name") })
        assertTrue(snapshot.tree.statements.last() is LuaAst.Error)
        assertNotNull(snapshot.index.table(3, 8))
        assertNull(LuaAstSnapshot.read(tokens))
        assertNull(LuaFormat.format(text, 2))
        assertEquals("a", LuaJavaCompletion.complete(text, text.length).get(1).get("insert").checkjstring())
        assertFalse(strict(text + "a)").incomplete)
    }

    @Test fun liveEditsAndUndoMatchFreshBindings() {
        val head = "local x=1\nlocal y=x\nlocal function f(x) "
        val initial = head + "return x end; print(y)"
        val changes = listOf(initial, head, head + "return x", head + "return x end; print(",
            head + "return x+y end; print(y)", head + "local y=x; return y end; print(x)",
            initial.replace("f(x)", "f(z)"), initial.replace("y=x", "z=x"),
            "local y=9; " + initial, "-- 😀\r\n" + initial)
        for (text in changes + changes.asReversed()) {
            val tokens = LuaBufferTokens.read(text)
            val expected = LuaAstParser.parse(tokens)
            val strict = LuaAstSnapshot.read(tokens)
            if (expected == null) {
                assertNull(text, strict)
                assertTrue(text, LuaAstSnapshot.read(tokens, completion = true)!!.incomplete)
                continue
            }
            val names = mutableMapOf<Int, Pair<Int, Boolean>>()
            LuaAstBindings.visit(tokens, expected) { i, id, captured -> names[i] = id to captured }
            val actual = mutableMapOf<Int, Pair<Int, Boolean>>()
            assertTrue(text, strict!!.visitNames { i, id, captured -> actual[i] = id to captured })
            assertEquals(text, names, actual)
            assertEquals(text, evidence(tokens, expected), evidence(tokens, strict.tree))
        }
    }

    @Test fun assignmentAndComparisonRolesComeFromTheTree() {
        val source = "local x=0; x,y=1,2; x~=1; print(x~=0); x=x- -x"
        val tokens = LuaBufferTokens.read(source)
        val index = strict(source).index
        assertEquals(listOf("R","W","R/W","R","W","R","R"),
            tokens.indices.filter { tokens[it].text == "x" }.map(index::role))
        val minus = tokens.indices.filter { tokens[it].text == "-" }
        assertFalse(index.isUnary(minus.first()))
        assertTrue(index.isUnary(minus.last()))
    }

    @Test fun differentOperatorAdjacencyAndChangedSeparatorsInvalidateReuse() {
        val valid = "local a=1; local b=a//2; print(b)"
        val old = strict(valid)
        assertNull(LuaAstSnapshot.read(LuaBufferTokens.read(valid.replace("//", "/ /"))))
        val changed = strict(valid.replace("; print", " + print"))
        assertSame(old.tree.statements.first(), changed.tree.statements.first())
        assertEquals(2, changed.tree.statements.size)
        val lexical = LayoutSource.sourceTokens("local x=1")
        assertNotSame(LuaAstSnapshot.read(lexical), LuaAstSnapshot.read(lexical))
    }
}
