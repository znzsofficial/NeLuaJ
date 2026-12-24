package com.nekolaska.editor

import com.nekolaska.layout.LayoutSource
import org.junit.Assert.*
import org.junit.Test

class LuaCompletionSyntaxTest {
    private val table = "-- 😀\r\nlocal t={name='Neko'}; "
    private val file = "local File=luajava.bindClass('java.io.File'); local f=File('x'); "
    private fun query(s: String) = LuaJavaCompletion.complete(s, s.length)

    @Test fun incompleteContextsMatchClosedOnesWithoutChangingOffsets() {
        for ((prefix, suffix) in listOf("print(" to ")", "do print(" to ") end",
                "local function run() if ok then print(" to ") end end",
                "local row = {" to "}", "print(rows[" to "])", "try print(" to ") end")) {
            val s = table + prefix + "t.na"
            val result = query(s)
            assertFalse(s, result.isnil())
            assertEquals(s.length - 2, result.get("start").checkint())
            val expected = LuaJavaCompletion.complete(s + suffix, s.length)
            assertEquals(expected.get(1).get("insert"), result.get(1).get("insert"))
            assertEquals("name", result.get(1).get("insert").checkjstring())
            assertTrue(runCatching { LuaScopes(LayoutSource.sourceTokens(s)) }.isFailure)
        }
    }

    @Test fun recoveredEndsBelongOnlyToTheCompletionSnapshot() {
        val source = table + "do print(t.na"
        val raw = LayoutSource.sourceTokens(source)
        val snapshot = LuaCompletionSyntax.parse(raw, true)
        assertEquals(listOf(")", "end"), snapshot.missing.map { it.expected })
        for ((i, node) in snapshot.missing.withIndex()) {
            assertEquals(raw.size + i, snapshot.scopes.functionEnd(node.opener))
            assertEquals(source.length, snapshot.tokens[raw.size + i].start)
            assertEquals(source.length, snapshot.tokens[raw.size + i].end)
        }
        assertEquals(LuaSyntax.Status.ERROR, LuaSyntax.check(source).status)
        assertNull(LuaFormat.format(source, 4))
    }

    @Test fun pendingMethodPreservesSuffixAndCannotSupplyArguments() {
        val raw = LayoutSource.sourceTokens("-- 😀\nlocal x=t:run; print(x)")
        val member = raw.indexOfFirst { it.text == "run" }
        val input = LuaCompletionSyntax.pendingCall(raw, member)
        assertEquals(raw.drop(member + 1), input.drop(member + 3))
        assertEquals(raw[member].end, input[member + 2].end)
        val snapshot = LuaCompletionSyntax.parse(input, false, raw[member].end)
        assertNull(snapshot.scopes.syntax.call(member + 1))
        val head = "local t={run=function() end}; do print(t:ru"
        val result = LuaJavaCompletion.complete(head + " end", head.length)
        assertEquals("run()", result.get(1).get("insert").checkjstring())
        assertTrue(LuaJavaCompletion.complete(head + " end; t.run=nil", head.length).isnil())
    }

    @Test fun incompleteJavaCallsAndSignatures() {
        val s = file + "if ok then print(f.getNa"
        assertEquals("getName()", query(s).get(1).get("insert").checkjstring())
        assertFalse(query(file + "local function test() print(f.compareTo(").isnil())
        assertTrue(query(file + "File( -- missing").isnil())
    }

    @Test fun middleRecoveryRequiresABoundaryAndKeepsTheSuffix() {
        val s = table + "do print(rows[t.na"
        val tail = "\r\nend\nlocal z=2"
        val raw = LayoutSource.sourceTokens(s + tail)
        val snapshot = LuaCompletionSyntax.parse(raw, false, s.length)
        assertEquals(listOf("]", ")"), snapshot.missing.map { it.expected })
        assertEquals(raw, snapshot.tokens.filter { it.start != it.end })
        assertEquals("name", LuaJavaCompletion.complete(s + tail, s.length).get(1).get("insert").checkjstring())
        for (suffix in listOf("end; t[k]=nil", "end; t.name=nil", "end; mutate(t)", "end; broken(", "] end")) {
            assertTrue(suffix, LuaJavaCompletion.complete(s + "\n" + suffix, s.length).isnil())
        }
    }

    @Test fun middleJavaCallsRespectLaterReassignment() {
        val s = file + "print(f.getNa"
        assertEquals("getName()", LuaJavaCompletion.complete(s + "; local y=1", s.length)
            .get(1).get("insert").checkjstring())
        assertTrue(LuaJavaCompletion.complete(s + "; f=nil", s.length).isnil())
        val call = file + "do f.compareTo("
        assertFalse(LuaJavaCompletion.complete(call + "\nend", call.length).isnil())
    }

    @Test fun rejectMismatchesShadowingAndNonTerminalDamage() {
        for (body in listOf("print(] t.na", "do local t=unknown(); print(t.na",
                "repeat print(t.na", "print(".repeat(9) + "t.na", "print('-- t.na",
                "print( -- t.na", "if ok then t[key]=nil; print(t.na")) {
            assertTrue(body, query(table + body).isnil())
        }
        val s = table + "print(t.na"
        assertTrue(LuaJavaCompletion.complete(s + "\nlocal y=2", s.length).isnil())
    }
}
