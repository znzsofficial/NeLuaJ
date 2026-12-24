package com.nekolaska.language

import org.junit.Assert.*
import org.junit.Test

class NullableAssignmentTest {
    private fun check(body: String, unsafe: Boolean = false) {
        val source = """
            --!nelua
            type User = { name: String }
            local function show(flag: Boolean)
                local u: User? = nil
                $body
                return u.name
            end
        """.trimIndent()
        val issues = NeLuaSource.analyze(source).issues
        val detail = "$body -> $issues"
        if (unsafe) assertTrue(detail, issues.any { "接收者可能为 nil" in it.message })
        else assertTrue(detail, issues.isEmpty())
    }

    @Test fun directAssignmentsReplacePriorKnowledge() {
        check("u = {name='a'}")
        check("u = {name='a'} do local u: User? = nil end")
        check("u = {name='a'} u = nil", true)
        check("u = {name='a'} u = fetch()", true)
        check("u = {name='a'} u = other", true)
        check("u = {name='a'} u = {name=u.name}")
    }

    @Test fun onlySurvivingAlternativesContributeToTheJoin() {
        check("if flag then u={name='a'} else u={name='b'} end")
        check("if flag then return '' else u={name='b'} end")
        check("if u == nil then u={name='fallback'} end")
        check("if flag then u={name='a'} end", true)
        check("u={name='a'} if flag then u=nil end", true)
        check("if flag then u={name='a'} else local u={name='b'} end", true)
    }

    @Test fun loopsAndCapturedWritesCannotEstablishPresence() {
        check("u={name='a'} while flag do u=nil break end", true)
        check("local function reset() u=nil end u={name='a'} reset()", true)
        check("u={name='a'} if flag then u=nil end local function get() return u.name end", true)
    }
}
