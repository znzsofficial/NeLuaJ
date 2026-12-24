package com.nekolaska.language

import org.junit.Assert.*
import org.junit.Test

class IpairsInferenceTest {
    @Test fun stableListSuppliesTypesBeforeBodyAnalysis() {
        val code = "type Row = { title: String }\nlocal row: Row = {title='a'}\n" +
            "local rows={row,row}\nfor index,item in ipairs(rows) do\n" +
            "local copy=item\nApi.show(index,copy.title)\nend"
        val result = NeLuaSource.analyze(code)
        val model = requireNotNull(result.semanticModel)
        assertEquals("Row", model.symbolAt(code.lastIndexOf("item"))?.displayType)
        assertEquals("Row", result.inferredBindings[code.indexOf("copy")])
        val index = code.lastIndexOf("index")
        val title = code.indexOf("copy.title")
        assertEquals("integer", result.argumentTypes[index until index + 5])
        assertEquals("string", result.argumentTypes[title until title + 10])
    }

    private fun check(input: String, expected: String?, before: String = "", body: String = "") {
        val code = "$before\nfor index,item in $input do $body\nprint(item) end"
        val model = requireNotNull(NeLuaSource.analyze(code).semanticModel) { code }
        val symbol = requireNotNull(model.symbolAt(code.lastIndexOf("item"))) { code }
        assertEquals(code, SemanticType.of(expected), symbol.type)
    }

    @Test fun onlyDirectUnmodifiedBuiltinIsTrusted() {
        val input = "ipairs({'a','b'})"
        check(input, "string", "do local ipairs=other end")
        for (before in listOf("local ipairs=other", "ipairs=other", "function ipairs(t) end",
            "local function change() ipairs=other end", "local _ENV=env", "_G.ipairs=other",
            "rawset(_G,'ipairs',other)", "getfenv().ipairs=other")) check(input, null, before)
        for (other in listOf("t.$input", "pairs({1})", "ipairs({1},2)", "ipairs({1}), state"))
            check(other, null)
    }

    @Test fun rejectUncertainElementsEscapesAndWrites() {
        for (list in listOf("{}", "{1,'b'}", "{nil,1}", "{1,more()}", "{1,[2]=2}", "{x=1}", "dynamic"))
            check("ipairs($list)", null)
        val head = "local xs={1,2}\n"
        check("ipairs(xs)", "integer", head + "for i,x in ipairs(xs) do print(x) end")
        for (change in listOf("xs={}", "xs[1]=false", "mutate(xs)", "local alias=xs alias[2]=false"))
            check("ipairs(xs)", null, head + change)
        check("ipairs(xs)", null, head, "xs[index]=false")
        check("ipairs(xs)", null, head, "item=false")
    }
}
