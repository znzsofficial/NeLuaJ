package com.nekolaska.language

import org.junit.Assert.*
import org.junit.Test

class ModernCleanupTest {
    @Test fun diagnosticsUseOriginalOffsetsAndRespectScopes() {
        for (body in listOf("defer await('x')", "try work() finally (await)('x') end")) {
            val source = "--!nelua\n-- 😀\n$body"
            assertEquals(source.indexOf("await"), NeLuaSource.analyze(source).issues.single().offset)
        }
        for (source in listOf(
            "local function await() end defer await()",
            "defer do local function later() return await('x') end end",
            "try work() finally while ready do try break finally done() end end end"
        )) assertTrue(source, ModernLua.analyze(source).issues.isEmpty())
    }

    @Test fun onlyExhaustiveProtectedExitsMakeFollowingCodeUnreachable() {
        fun flow(code: String): List<String> {
            val source = "--!nelua\n$code"
            val result = NeLuaSource.analyze(source)
            assertTrue(result.issues.toString(), result.issues.isEmpty())
            return SemanticChecks.modern(source, result).filter { it.kind == SemanticChecks.Kind.FLOW }.map { it.text }
        }
        assertEquals(listOf("dead"), flow("try return 1 catch(e) return e finally clean() end dead()"))
        assertEquals(listOf("dead"), flow("try return 1 finally clean() end dead()"))
        assertTrue(flow("try return 1 catch(e) log(e) end live()").isEmpty())
    }

    @Test fun generatedClosuresDoNotShiftFollowingLinesOrHideCatchBindings() {
        val source = "--!nelua\ntry\n error(1)\ncatch -- comment\n(e)\n defer log(e)\nfinally\n clean()\nend\nreturn 42"
        val result = NeLuaSource.analyze(source)
        assertTrue(result.issues.toString(), result.issues.isEmpty())
        assertEquals(source.count { it == '\n' }, result.text.count { it == '\n' })
        assertEquals(source.indexOf("42"), result.originalOffset(result.text.indexOf("42")))
        assertFalse(SemanticChecks.modern(source, result).any { it.text == "e" })
    }
}
