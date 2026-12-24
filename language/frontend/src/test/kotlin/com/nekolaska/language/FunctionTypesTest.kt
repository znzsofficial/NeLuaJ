package com.nekolaska.language

import org.junit.Assert.*
import org.junit.Test

class FunctionTypesTest {
    private fun valid(source: String): ModernLua.Result = NeLuaSource.analyze(source).also {
        assertTrue("$source: ${it.issues}", it.issues.isEmpty())
    }

    private fun bad(source: String, fragment: String, message: String) {
        val issues = NeLuaSource.analyze(source).issues
        assertTrue("$source: $issues", issues.any { it.offset == source.lastIndexOf(fragment) && message in it.message })
    }

    @Test fun emptyNilAndTrailingNilKeepTheirWidths() {
        val head = "local function none(): () end local function one(): (nil) return nil end " +
            "local function pair(): (Int,String?) return 1,nil end "
        val code = head + "local a=none() local b=one() local x,y=pair()"
        val model = requireNotNull(valid(code).semanticModel)
        fun slots(call: String) = code.lastIndexOf(call).let { model.returnsAt(it until it + call.length) }
        assertEquals(SemanticModel.Returns(emptyList(), false), slots("none()"))
        assertEquals(listOf(SemanticType.Nil), slots("one()")?.slots)
        assertEquals(listOf(SemanticType.of("Int"), SemanticType.of("String?")), slots("pair()")?.slots)
        valid(head + "local function f(): (nil) return (none()) end")
        bad(head + "local function f(): (nil) return none() end", "none()", "实际返回 0")
        bad(head + "local function f(): () return one() end", "one()", "实际返回 1")
        bad("local function f(): (Int?) return end", "return", "实际返回 0")
        bad("local function f(): (Int?) if flag then return nil end end", "): (", "需要返回")
    }

    @Test fun exactReturnChecksExpandedSlotsAndPreservesSingleAnnotation() {
        val head = "local function pair(): Int return 2,false end "
        valid(head + "local function ok(): (Int,Boolean) return pair() end")
        valid(head + "local function ok(): (Int) return (pair()) end")
        bad(head + "local function f(): (Int,String) return pair() end", "pair()", "第 2 个返回值")
        bad(head + "local function f(): (Int,Boolean) return (pair()) end", "(pair())", "实际返回 1")
        bad(head + "local function f(): (Int) return pair() end", "pair()", "实际返回 2")
        bad(head + "local a,b:Int=(pair())", "(pair())", "nil")
        valid("local function f(...): (Int,String?) return 1,... end")
        bad("local function f(...): (Int,String?) return false,... end", "false", "第 1 个返回值")
        valid("local function f(): (Int,String) return unknown() end")
        bad("local function f(): (Int) return if flag then 1 else false end", "false", "第 1 个返回值")
        bad("local function f(): (Int,Int) return if flag then 1 else 2 end", "if flag", "实际返回 1")
    }

    @Test fun callbackArgumentsReturnsAndDefaults() {
        val head = "local function use(cb:(Int)->(String,Int?)): (String,Int?) return cb(2) end "
        valid(head + "local function ok(n:Int=4) return 'x',n end use(ok)")
        bad(head + "local function wrong(n:String) return 'x',1 end use(wrong)", "wrong", "形参")
        bad(head + "use(function(n) return 'x',false end)", "function(n)", "第 2 个返回值")
        bad(head + "use(false)", "false", "第 1 个参数")
        bad("local function run(cb:(Int)->()) cb(false) end", "false", "第 1 个参数")
        bad("local function run(cb:()->(String,Int)) local a,b:String=cb() end", "cb()", "integer")
        valid("local function run(cb:()->()?) if cb then cb() end end")
        valid("type Actions = { run: ()->(Int) } local function run(a:Actions?) return a?.run() end")
        bad("local function run(cb:()->()?) cb() end", "cb()", "判空")
    }

    @Test fun callbackArityIsAdviceAndUsesAdjustedArgumentCount() {
        val code = "local function pair(): (Int,String) return 1,'x' end " +
            "local function run(cb:(Int,String)->()) cb(pair()) cb((pair())) cb(dynamic()) end"
        val findings = SemanticChecks.modern(code, valid(code)).filter { it.kind == SemanticChecks.Kind.ARITY }
        assertEquals(listOf(code.indexOf("cb((pair")), findings.map { it.start })
    }

    @Test fun nestedCallbacksAndContainersUseBalancedSlots() {
        val type = "(Map<String,Int>,(Int,String)->(Int))->(String,()->())"
        val signature = requireNotNull(LuaSignature.of(LuaPrimitives.canonical(type)))
        assertEquals(listOf("Map<string,integer>", "(integer,string)->(integer)"), signature.parameters)
        assertEquals(listOf("string", "()->()"), signature.returns)
        valid("local handlers:Map<String,$type> = {}")
        valid("local cb:(Int)->(Int)=dynamic() local f:Function=cb local x:Int=cb(3)")
        bad("local cb:(Int)->(Int)=dynamic() local f:(String)->(Int)=cb", "cb", "声明类型")
        bad("local cb:(Int)->(Int)=dynamic() local f=cb f(false)", "false", "第 1 个参数")
    }
}
