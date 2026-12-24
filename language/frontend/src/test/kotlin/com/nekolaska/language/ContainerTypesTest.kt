package com.nekolaska.language

import org.junit.Assert.*
import org.junit.Test

class ContainerTypesTest {
    private fun valid(source: String): ModernLua.Result {
        val result = NeLuaSource.analyze(source)
        assertTrue("$source: ${result.issues}", result.issues.isEmpty())
        return result
    }

    private fun mismatch(source: String, at: String, message: String) {
        val result = NeLuaSource.analyze(source)
        assertTrue("$source: ${result.issues}", result.issues.any {
            it.offset == source.lastIndexOf(at) && message in it.message
        })
    }

    @Test fun nestedAliasesKeepNullableElementsAndContainersDistinct() {
        assertEquals("Map<string,Map<integer,java.lang.String?[]>[]?>?",
            LuaPrimitives.canonical("Map<String,Map<Int,java.lang.String?[]>[]?>?"))
        valid("local a: String?[] = {nil,'ok'} local b: String[]? = nil")
        valid("local a: Map<String, Int[]> = {first={1,2}} a.first={3} a.first=nil")
        mismatch("local a: Map<String, Int[]> = {first={1,false}}", "false", "容器元素")
        mismatch("local a: Int[] = {1} local b: String[] = a", "a", "声明类型")
        mismatch("local a: Int[] = nil", "nil", "声明类型")
        mismatch("local a: Int[] = 4", "4", "声明类型")
    }

    @Test fun keysAndValuesAreCheckedAtConstructionAndOnLaterWrites() {
        val list = "local xs: Int[] = {} "
        val map = "local m: Map<String, Int> = {} "
        valid(list + "xs[1]=2 xs[1]=nil xs[2]=dynamic()")
        valid(map + "m.a=1 m['a']=nil local n: Int = m.a ?? 0")
        mismatch(list + "xs['bad']=1", "'bad'", "下标")
        mismatch(list + "local x=xs[false]", "false", "下标")
        mismatch(list + "xs[1]='bad'", "'bad'", "声明类型")
        mismatch(map + "m.a=false", "false", "声明类型")
        mismatch(map + "m[nil]=2", "nil", "下标")
        mismatch(map + "m = {1}", "1", "下标")
        mismatch("local a: Int[] = {x=42}", "x", "下标")
        mismatch("local a: Map<Int,String> = {['1']='a'}", "'1'", "下标")
        mismatch("local a: Map<Int,String> = {} a.name='ok'", "name", "下标")
    }

    @Test fun lookupNeedsNilHandlingAndIterationKeepsRowType() {
        val head = "type Row = { title: String }\nlocal rows: Row[] = {{title='one'}}\n" +
            "local byId: Map<String,Row> = {}\n"
        val text = head + """
            local saved=byId['key']
            if saved ~= nil then Api.show(saved.title) end
            for i,row in ipairs(rows) do Api.show(i,row.title) end
            for k,entry in pairs(byId) do Api.show(k,entry.title) end
            Api.take(rows,byId)
        """.trimIndent()
        val result = valid(text)
        fun arg(fragment: String, name: String, expected: String) {
            val offset = text.indexOf(fragment) + fragment.indexOf(name)
            assertEquals(name, expected, result.argumentTypes[offset until offset + name.length])
        }
        arg("saved.title", "saved.title", "string")
        arg("i,row.title", "i", "integer")
        arg("i,row.title", "row.title", "string")
        arg("k,entry.title", "k", "string")
        arg("k,entry.title", "entry.title", "string")
        arg("rows,byId", "rows", "table")
        arg("rows,byId", "byId", "table")
        mismatch(head + "local x: Row = rows[1]", "rows[1]", "声明类型")
        mismatch(head + "return rows[1].title", "title", "nil")
        mismatch(head + "local first: Row = byId.missing", "byId.missing", "声明类型")
        mismatch(head + "rows[2]={}", "{}", "缺少字段")
        mismatch("local a: Int[]? = nil return a[1]", "1", "nil")
    }

    @Test fun parametersReturnsAndShadowedIterators() {
        val fn = "local function read(a: Map<String,Int>): Int[] return {a.count ?? 0} end "
        valid(fn + "local a: Int[] = read({count=1})")
        mismatch(fn + "read({count=false})", "false", "容器元素")
        mismatch("local function bad(): Int[] return {true} end", "true", "容器元素")
        val code = "local pairs = other local m:Map<String,Int> = {} for k,v in pairs(m) do print(v) end"
        assertEquals(SemanticType.Unknown, valid(code).semanticModel!!.symbolAt(code.lastIndexOf('v'))!!.type)
    }

    @Test fun finalCallsExpandOnlyInSequencePosition() {
        val fn = "local function pair() return 1, 'wrong' end "
        mismatch(fn + "local xs:Int[] = {pair()}", "pair()", "第 2 个返回值")
        valid(fn + "local xs:Int[] = {(pair())} local ys:Int[] = {pair(), 3}")
        valid(fn + "local scores:Map<String,Int> = {a=pair()}")
        valid("local function none() end local m:Map<String,Int> = {none()}")
    }
}
