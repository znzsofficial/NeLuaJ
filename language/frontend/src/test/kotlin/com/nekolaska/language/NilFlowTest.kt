package com.nekolaska.language

import org.junit.Assert.*
import org.junit.Test

class NilFlowTest {
    private fun check(body: String, unsafe: Boolean = false) {
        val source = """
            --!nelua
            type User = { name: String }
            local function f(u: User?, v: User?, flag: Boolean)
                $body
            end
        """.trimIndent()
        val issues = NeLuaSource.analyze(source).issues
        val message = "$body -> $issues"
        if (unsafe) assertTrue(message, issues.any { "接收者可能为 nil" in it.message })
        else assertTrue(message, issues.isEmpty())
    }

    @Test fun groupedAndNegatedChecksProtectOnlyTheReachedPath() {
        check("if not (nil == (u)) then return u.name end")
        check("if not u or not v then return end return u.name, v.name")
        check("return (u and v) and u.name .. v.name")
        check("return not (u ~= nil) or u.name")
        check("if u or v then return u.name end", unsafe = true)
        check("if not u and not v then return end return u.name", unsafe = true)
        check("if not u then return u.name end", unsafe = true)
    }

    @Test fun branchesMergeOnlyWhatEveryContinuingPathProves() {
        check("if not u then return elseif not v then return u.name else return v.name end")
        check("if u then local x=u.name else return end return u.name")
        check("if u and flag then return elseif u then local x=u.name else return end return u.name")
        check("if (u and flag) or (u and v) then return u.name end")
        check("if u then return elseif flag then return end return u.name", unsafe = true)
        check("if flag then local x=1 elseif not u then return end return u.name", unsafe = true)
    }

    @Test fun expressionAndLoopGuardsRespectScopeAndMutation() {
        check("return if not u then '' else u.name")
        check("while u and flag do return u.name end")
        check("while u do break end return u.name", unsafe = true)
        check("if u then local u: User? = nil return u.name end", unsafe = true)
        check("local function clear() u=nil end if u and flag then clear() return u.name end", unsafe = true)
    }
}
