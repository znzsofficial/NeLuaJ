package com.nekolaska.language

import org.junit.Assert.*
import org.junit.Test

class SemanticChecksTest {
    private fun check(code: String): List<SemanticChecks.Finding> {
        val source = "--!nelua\n$code"
        val parsed = NeLuaSource.analyze(source)
        assertTrue(parsed.issues.toString(), parsed.issues.isEmpty())
        return SemanticChecks.modern(source, parsed)
    }

    @Test fun knownPrimitiveOperations() {
        assertEquals(listOf("+", "<", "b", "n"), check(
            "local b: boolean=true local n=3 local t=b+1 local s=n<'a' b() return n[1]"
        ).filter { it.kind == SemanticChecks.Kind.OPERATION }.map { it.text })
        assertTrue(check("local x=require('x') local v=x+false return '1'+2,v").isEmpty())
    }

    @Test fun declarationsRespectLexicalIdentityAndOriginalOffsets() {
        val body = "local name: String='😀' do local name=0 end local _skip=0\n" +
            "local v=1 local w=0 w=2 local function f(x=v) return $\"{name}\" end return f"
        val issue = check(body).single { it.kind == SemanticChecks.Kind.UNUSED }
        assertEquals("--!nelua\n".length + body.indexOf("name=0"), issue.start)
        assertEquals("name", issue.text)
        assertNull(issue.replacement)
        assertTrue(check("local a,b=1,2 return function() return a+b end").isEmpty())
    }

    @Test fun duplicateKeysStayInTheirOwnConstructor() {
        val code = "local t={name='😀', inner={name=2},\n ['name']=3, name=4} return t"
        val duplicates = check(code).filter { it.kind == SemanticChecks.Kind.DUPLICATE_KEY }
        assertEquals(2, duplicates.size)
        assertTrue(duplicates.all { it.message.contains("第 2 行") && it.replacement == null })
        assertTrue(check("local k='name' return {name=1,[k]=2}").isEmpty())
        assertEquals(32, check("local a=0\n".repeat(50)).size)
    }

    @Test fun typoSuppressesOnlyItsActualTarget() {
        val code = "local username=1 do local username=2 print(usernmae) end"
        val findings = check(code)
        assertEquals(listOf(SemanticChecks.Kind.UNUSED, SemanticChecks.Kind.NAME), findings.map { it.kind })
        assertEquals("--!nelua\nlocal ".length, findings.first().start)
        assertEquals("username", findings.last().replacement)
    }

    @Test fun nullableReceiversAndShortCircuit() {
        assertTrue(check("local t: table?=nil return t and t[1]").isEmpty())
        assertTrue(check("local t: table?=nil return t and t.x").isEmpty())
        assertTrue(check("local t: table?=nil if t==nil then return end return t[1]").isEmpty())
        assertEquals("t", check("local t: table?=nil return t[1]").single().text)
        assertEquals("f", check("local f: Callback?=nil return f()").single().text)
    }

    @Test fun partialInputAndLimit() {
        val source = "--!nelua\nlocal x="
        assertTrue(SemanticChecks.modern(source, NeLuaSource.analyze(source)).isEmpty())
        assertEquals(32, check("local n=true\n" + "local value=n+1\n".repeat(60)).size)
    }

    @Test fun redundantNilSeparatesHighlightFromEditWithoutDroppingComments() {
        val text = "-- 😀\r\nlocal value \t= nil -- note\r\nprint(value)"
        val findings = SemanticChecks.modern(text, NeLuaSource.analyze(text))
        val issue = findings.single()
        assertEquals(SemanticChecks.Kind.REDUNDANT_NIL, issue.kind)
        assertEquals("= nil", text.substring(issue.start, issue.end))
        assertEquals(" \t= nil", issue.expected)
        assertEquals(issue.expected, text.substring(issue.editStart, issue.end))
        val result = text.replaceRange(issue.editStart, issue.end, requireNotNull(issue.replacement))
        assertEquals("-- 😀\r\nlocal value -- note\r\nprint(value)", result)
        assertTrue(check(result).isEmpty())
    }

    @Test fun onlyPlainSingleNilDeclarationsAreEditable() {
        for (code in listOf(
            "local a,b=nil,nil", "local a=nil or false", "local a=nil,print(1)",
            "local a=--note\nnil", "local a=\r\nnil", "local a --[[x]] = nil",
            "local a=(nil)", "local a: String? = nil", "local _ENV=nil",
            "local a=nil\n(print)('x')"
        )) assertTrue(code, check(code).none { it.kind == SemanticChecks.Kind.REDUNDANT_NIL })
    }

    @Test fun unusedFixOnlyChangesTheDeclarationAndKeepsEffects() {
        val text = "local cached = print('side effect') -- keep"
        val finding = SemanticChecks.modern(text, NeLuaSource.analyze(text)).single()
        assertEquals(SemanticChecks.Kind.UNUSED, finding.kind)
        assertEquals("cached", finding.expected)
        assertEquals("_cached", finding.replacement)
        val result = text.replaceRange(finding.editStart, finding.end, requireNotNull(finding.replacement))
        assertEquals("local _cached = print('side effect') -- keep", result)
        assertTrue(check(result).isEmpty())
        for (code in listOf(
            "local cached=0 local _cached=1", "local cached=0 return function() return _cached end",
            "local cached=0 do local cached=1 end", "local cached: Int=1", "local a,b=1,2",
            "local ENV=1", "local _ENV={} local cached=1"
        )) assertTrue(code, check(code).filter { it.kind == SemanticChecks.Kind.UNUSED }.all { it.replacement == null })
        assertTrue(check("local a=0 return function() a=a+1 end").none { it.kind == SemanticChecks.Kind.UNUSED })
    }
}
