package com.nekolaska.language

import org.junit.Assert.*
import org.junit.Test

class CallContractsTest {
    @Test fun literalStoresFollowReadOrderAndBranchAgreement() {
        val head = "local function f(x:Int) end local t={x=1} "
        mismatch(head + "f(t.x) t.x=false f(t.x)", "t.x", "第 1 个参数")
        mismatch(head + "t.x=false t.y=t.x t.x=1 f(t.y)", "t.y", "第 1 个参数")
        mismatch(head + "if flag then t.x=false else t['x']=true end f(t.x)", "t.x", "第 1 个参数")
        mismatch(head + "if flag then return else t.x='bad' end f(t.x)", "t.x", "第 1 个参数")
        mismatch(head + "t.user={name='bad'} f(t.user.name)", "t.user.name", "第 1 个参数")
        for (body in listOf("t.x=false t.x=1", "if flag then t.x=false end", "t.x=false t[k]=1",
            "t.x=false local a=t a.x=1", "t.x=false while flag do t.x=1 end", "t.x=false t.x=nil"))
            assertTrue(body, check(head + body + " f(t.x)").isEmpty())
    }

    @Test fun secondResultFieldsRespectAliasesAndParentheses() {
        val head = "local function load() return true,{profile={name='ok'}} end local function f(x:Int) end "
        val direct = head + "local ok,row=load() "
        mismatch(direct + "f(row.profile.name)", "row.profile.name", "第 1 个参数")
        mismatch(direct + "local alias=row f(alias.profile.name)", "alias.profile.name", "第 1 个参数")
        for (extra in listOf("local alias=row escape(alias)", "local p=row.profile", "row[key]=other", "escape(row)"))
            assertTrue(extra, check(direct + extra + " f(row.profile.name)").isEmpty())
        val grouped = NeLuaSource.analyze(head + "local ok,row=(load()) return row.profile.name")
        assertTrue(grouped.tableSuggestions(grouped.editorText.lastIndexOf("name")).isEmpty())
    }

    @Test fun factoryWritesRequireFreshResultsOnEveryPath() {
        val header = "local shared={id=1} local function make(flag) if flag then return {id=1} end return "
        val body = " end local row=make(flag) local alias=row alias.id='bad' "
        fun fields(other: String, extra: String) : Map<String, String> {
            val text = header + other + body + extra + " return row.id"
            return NeLuaSource.analyze(text).tableSuggestions(text.lastIndexOf("id"))
        }
        assertEquals("string", fields("{id=2}", "")["id"])
        assertEquals("boolean", fields("{id=2}", "row.id=false")["id"])
        assertTrue(fields("shared", "").isEmpty())
        for (escape in listOf("alias.id=nil", "alias[k]=1", "mutate(alias)", "local function f() alias.id=2 end"))
            assertTrue(escape, fields("{id=2}", escape).isEmpty())
    }

    @Test fun distinguishesEmptyNilAndOpenTailsAtTheCallSite() {
        val head = "local function none() return end local function one() return nil end " +
            "local function pair() return 1, 'x' end local function wrap() return 1, none() end " +
            "local function maybe(x) if x then return 1 end return 1,2 end " +
            "local function rest(...) return 1,... end local function f(x:Int) end "
        val source = head + "f(none()) f(pair()) f((pair())) f(wrap()) f(maybe(true)) f(dynamic()) f(rest()) local v=one()"
        val result = NeLuaSource.analyze(source)
        assertTrue(result.issues.toString(), result.issues.isEmpty())
        val model = requireNotNull(result.semanticModel)
        fun returns(call: String): SemanticModel.Returns {
            val start = source.lastIndexOf(call)
            return requireNotNull(model.returnsAt(start until start + call.length))
        }
        assertEquals(SemanticModel.Returns(emptyList(), false), returns("none()"))
        assertEquals(listOf(SemanticType.Nil), returns("one()").slots)
        assertEquals(listOf(SemanticType.of("Int"), SemanticType.of("String")), returns("pair()").slots)
        assertEquals(SemanticModel.Returns(listOf(SemanticType.of("Int")), false), returns("wrap()"))
        assertTrue(returns("dynamic()").open)
        assertEquals(SemanticModel.Returns(listOf(SemanticType.of("Int")), true), returns("rest()"))
        assertTrue(returns("maybe(true)").open)
        val warnings = SemanticChecks.modern(source, result).filter { it.kind == SemanticChecks.Kind.ARITY }
        assertEquals(listOf(source.indexOf("f(none"), source.indexOf("f(pair")), warnings.map { it.start })
        assertTrue(check(head + "f(one())").isNotEmpty())
        assertTrue(check(head + "f((none()))").isNotEmpty())
        assertTrue(check(head + "local a,b:Int=wrap()").isNotEmpty())
    }

    @Test fun asyncResultAndNullableBranchesKeepTheirBoundaries() {
        val head = "local async function load() return false end local fetch=load "
        mismatch(head+"local n:Int=await fetch()", "await", "实际值")
        assertTrue(check(head+"local n:Boolean=await fetch()").isEmpty())
        val maybe = "local function maybe(x) if x then return nil end return 'ok' end local s=maybe(flag) "
        mismatch(maybe+"local label:String=s", "s", "实际值")
        assertTrue(check(maybe+"if s~=nil then local label:String=s end").isEmpty())
    }

    @Test fun knownTableFunctionsAndExpressionResults() {
        val head = "local t={go=function(n:Int) end} "
        mismatch(head+"t.go(false)", "false", "第 1 个参数")
        mismatch(head+"local h=t['go'] h('bad')", "'bad'", "第 1 个参数")
        mismatch(head+"local v=if flag then 'a' else 'b' t.go(v)", "v)", "第 1 个参数")
        mismatch(head+"local v=when x case 1 then true default false end t.go(v)", "v)", "第 1 个参数")
        assertTrue(check(head+"t.go=other t.go(false)").isEmpty())
        assertTrue(check(head+"escape(t) t.go(false)").isEmpty())
        assertTrue(check(head+"t:go(false)").isEmpty())
        val source = "local function get() return false end local v=get() return v+1"
        assertTrue(SemanticChecks.modern(source, NeLuaSource.analyze(source)).any { it.kind == SemanticChecks.Kind.OPERATION })
    }

    @Test fun returnEvidenceFollowsAliasesAndOnlyExpandsTheFinalCall() {
        mismatch("local function id(x) return x end local n:Int=id(1) local m:Int=id(false)", "id(false)", "实际值")
        val head = "local function pair() return 1,'bad' end local alias=pair " +
            "local function pass() return alias() end local function consume(a:Int,b:Int) end "
        mismatch(head+"consume(pass())", "pass()", "第 2 个参数")
        mismatch(head+"local a,b=pass() consume(a,b)", "b)", "第 2 个参数")
        mismatch(head+"local x,y:Int=pass()", "pass()", "实际值")
        assertTrue(check(head+"consume((pass())) consume(pair(),1)").isEmpty())
    }

    @Test fun constructorsAndBranchesPreserveProvenTypesOnly() {
        val head = "local function f(n:Int) end "
        for (expr in listOf("t.user.name", "t['user'].name", "1 < 2", "'a'..2")) {
            mismatch(head+"local t={user={name='bad'}} f($expr)", expr, "第 1 个参数")
        }
        mismatch(head+"local function make() return {x=false} end local t=make() f(t.x)", "t.x", "第 1 个参数")
        mismatch(head+"local {x}={x=false} f(x)", "x)", "第 1 个参数")
        mismatch(head+"local function g(b) if b then return 'a' end return 'b' end f(g(true))", "g(true)", "第 1 个参数")
        for (body in listOf("local t={x=false} t.x=1 f(t.x)", "local t={x=false} mutate(t) f(t.x)",
            "local function g(b) if b then return 'a' end return 1 end f(g(false))",
            "local function g() return g() end f(g())", "local t={x=false} local a=t a.x=1 f(t.x)"))
            assertTrue("$body ${check(head+body)}", check(head+body).isEmpty())
    }

    private fun check(source: String) = NeLuaSource.analyze(source).issues
    private fun mismatch(source: String, marker: String, parameter: String) {
        val errors = check(source)
        assertEquals("$source $errors", 1, errors.size)
        assertEquals(source.lastIndexOf(marker), errors.single().offset)
        assertTrue(errors.single().message, parameter in errors.single().message)
    }

    @Test fun directCallsAndStableAliasesUseTheDeclaredParameter() {
        val add = "local function add(a: Int, b: Int): Int return a+b end\n"
        mismatch(add + "return add(1, '2')", "'2'", "第 2 个参数")
        mismatch(add + "local run=add local s='bad' return run(s, 2)", "s,", "第 1 个参数")
        mismatch("local f = function(s: String) end f(42)", "42", "第 1 个参数")
        mismatch("function echo(s: String) return s end echo(false)", "false", "第 1 个参数")
        mismatch("---@param n integer\nlocal function f(n) end f('bad')", "'bad'", "第 1 个参数")
        mismatch(add + "local function n(): String return 's' end return add(1,n())", "n()", "第 2 个参数")
        mismatch("local function f(n: Int) if n>0 then f('bad') end end", "'bad'", "第 1 个参数")
    }

    @Test fun optionalDefaultAndShapeContracts() {
        val f = "local function f(n: Int=3, name: String?, ...) end\n"
        assertTrue(check(f + "f() f(nil,nil) f(4,'ok',false)").isEmpty())
        mismatch(f + "f(false)", "false", "第 1 个参数")
        val g = "local function g(n: Int) end local n: Int? = get() "
        mismatch(g + "g(n)", "n)", "第 1 个参数")
        assertTrue(check(g + "if n ~= nil then g(n) end").isEmpty())
        mismatch("type User = {age: Int} local function show(u: User) end show({age='bad'})",
            "'bad'", "第 1 个参数")
    }

    @Test fun dynamicCallsCannotBorrowAnotherFunctionsContract() {
        val head = "local function f(n: Int) end "
        for (source in listOf(
            head + "do local f=function(x) end f('ok') end",
            head + "f=unknown f('ok')",
            head + "local x=1 x=unknown f(x)",
            head + "f(get()) f(...) f(t.value) t:f('ok')",
            "function f(n: Int) end f=other f('ok')",
            "local function f(x) return x end f(false) f('ok')"
        )) assertTrue("$source ${check(source)}", check(source).isEmpty())
    }
}
