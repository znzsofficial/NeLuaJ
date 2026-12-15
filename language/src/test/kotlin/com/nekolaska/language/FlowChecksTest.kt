package com.nekolaska.language

import com.nekolaska.editor.LuaAstParser
import org.junit.Assert.assertEquals
import org.junit.Test

class FlowChecksTest {
    private fun reports(source: String): List<String> {
        val tokens = LuaLexer.tokenize(source)
        val tree = requireNotNull(LuaAstParser.parse(tokens))
        return buildList { FlowChecks.scan(tree, tokens) { i, _ -> add(tokens[i].text) } }
    }

    @Test fun exhaustiveBranchesExitButIndividualReturnsDoNotLeak() {
        assertEquals(listOf("dead"), reports(
            "if a then return 1 elseif b then return 2 else do return 3 end end dead() again()"))
        assertEquals(emptyList<String>(), reports(
            "local function f() return 1 end if a then return f() end ok()"))
    }

    @Test fun loopJumpsStayWithinTheirOwnLoopAndLabelsRestoreReachability() {
        assertEquals(listOf("skip", "finish"), reports(
            "while a do if x then continue skip() end break finish() ::next:: ok() end live()"))
        assertEquals(emptyList<String>(), reports(
            "while a do if x then goto next end break ::next:: ok() end live()"))
    }

    @Test fun suppressesNestedReportsInsideDeadCodeAndKeepsLiveFunctionsIndependent() {
        assertEquals(listOf("first", "local"), reports(
            "local f = function() do return 1 end first() end " +
            "do return 2 end local g = function() do return 3 end nested() end"))
        assertEquals(emptyList<String>(), reports("defer do return end ok()"))
    }
}
