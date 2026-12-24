package com.nekolaska.language

import org.junit.Assert.*
import org.junit.Test

class StructuredModuleResultsTest {
    @Test fun callbackLeavesInMutableContainersUseOnlyExportedIdentities() {
        val graph = ModuleContracts()
        fun add(path: String, source: String) {
            val (result, contribution) = ModuleContracts.Contribution.analyze(path, source.trimIndent())
            assertTrue("$path: ${result.issues}", result.issues.isEmpty())
            contribution.link(graph)
        }
        add("cards.lua", """
            export type Row = { name:String }
            return {save=function(xs:Map<String,(Row)->(Row?[])[]>) end}
        """)
        add("other.lua", "export type Row = { name:String } return {}")
        add("main.lua", """
            import type "cards.Row" as Item
            import type "other.Row" as Other
            type Row = { name:String }
            local api=require('cards')
            local same:Map<String,(Item)->(Item?[])[]> = {}
            local wrong:Map<String,(Item)->(Other?[])[]> = {}
            local hidden:Map<String,(Row)->(Other?[])[]> = {}
            api.save(same)
            api.save(wrong)
            api.save(hidden)
        """)
        val warning = graph.warnings().single()
        assertTrue(warning, "main.lua:9 " in warning && "cards.Row" in warning && "other.Row" in warning)
        assertTrue(warning, "Map<string,(Item)->(Other?[])[]>" in warning)
    }

    @Test fun callbackAndDeclaredTuplePreserveNestedSlotsAndOpenTail() {
        val code = """
            local f:()->(Map<String,Int?[]>,(Int)->(String),nil) = read()
            local function fixed(): (Map<String,Int?[]>,(Int)->(String),nil) return f() end
            local function open(...) return (fixed()),... end
            local a,b,c=fixed()
            local x=open()
        """.trimIndent()
        val result = NeLuaSource.analyze(code)
        assertTrue(result.issues.toString(), result.issues.isEmpty())
        val model = requireNotNull(result.semanticModel)
        fun slots(call: String) = code.lastIndexOf(call).let { requireNotNull(model.returnsAt(it until it + call.length)) }
        val fixed = slots("fixed()")
        assertEquals(fixed, slots("f()"))
        assertFalse(fixed.open)
        assertTrue(fixed.slots[0] is SemanticType.MapType)
        assertTrue(fixed.slots[1] is SemanticType.Callback)
        assertEquals(listOf("Map<string,integer?[]>", "(integer)->(string)", "nil"), fixed.slots.map { it.canonical })
        assertEquals(SemanticModel.Returns(fixed.slots.take(1), true), slots("open()"))
    }
}
