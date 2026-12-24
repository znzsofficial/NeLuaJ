package com.nekolaska.language

import org.junit.Assert.*
import org.junit.Test

class ModuleShapesTest {
    private val cards = """
        export type Meta = { title: String }
        export type Row = { points: Int, label: String?, meta: Meta? }
        return { read = function(): (Boolean,Row) return dynamic() end,
                 save = function(row:Row) end }
    """.trimIndent()

    private fun facts(path: String, code: String): ModuleContracts.Contribution {
        val (result, contribution) = ModuleContracts.Contribution.analyze(path, code)
        assertTrue("$code: ${result.issues}", result.issues.isEmpty())
        return contribution
    }

    private fun graph(vararg parts: ModuleContracts.Contribution) = ModuleContracts().also { graph ->
        parts.forEach { it.link(graph) }
    }

    @Test fun importedFieldsAreCheckedAgainstTheCurrentDraftOnly() {
        val client = facts("main.lua", """
            import type "cards.Row" as Item
            local r:Item = {points=2}
            local n:Int=r.points
            r.points=3
            return n
        """.trimIndent())
        val provider = facts("cards/init.lua", cards)
        assertTrue(graph(client, provider).warnings().isEmpty())
        val draft = facts("cards/init.lua", cards.replace("points: Int", "points: String"))
        val issues = graph(draft, client).warnings()
        assertEquals(issues.toString(), 3, issues.size)
        for (line in 2..4) assertTrue(issues.any { it.startsWith("main.lua:$line ") && "string" in it && "integer" in it })
        assertTrue(graph(provider, client).warnings().isEmpty())
        assertTrue(graph(client).warnings().single().contains("cards.Row"))
        assertTrue(graph(client, facts("cards.lua", cards.replace("export type Row", "type Row"))).warnings().single().contains("未导出"))
        assertTrue(graph(client, provider, facts("cards.lua", cards)).warnings().single().contains("不唯一"))
    }

    @Test fun explicitContractsCheckLiteralsParametersAndReturnsWithoutSealingTables() {
        val client = facts("main.lua", """
            import type "cards.Row"
            local function save(value:Row) end
            save({label='no points'})
            local function f():Row return {points=false} end
            local row:Row = {points=1, extra=2, meta={title=false}}
            local other:Row = {[key]=unknown()}
            local n:String=row['points']
        """.trimIndent())
        val issues = graph(client, facts("cards.lua", cards)).warnings()
        assertEquals(issues.toString(), 4, issues.size)
        assertTrue(issues[0].contains("缺少字段 points"))
        assertTrue(issues[1].contains("Row.points"))
        assertTrue(issues[2].contains("Row.meta.title"))
        assertTrue(issues[3].contains("integer"))
    }

    @Test fun aliasesReferToTheDeclaringModuleAndPrivateNamesNeverLeak() {
        val client = facts("main.lua", """
            import type "cards.Row" as Item
            import type "other.Row" as Wrong
            type Row = { title: String }
            local api=require('cards')
            local ok,item:Item=api.read()
            local ok2,wrong:Wrong=api.read()
            local ok3,private:Row=api.read()
            api.save(item)
            api.save(wrong)
            api.save(private)
        """.trimIndent())
        val graph = graph(client, facts("other.lua", cards), facts("cards.lua", cards))
        val issues = graph.warnings()
        assertEquals(issues.toString(), 2, issues.size)
        assertTrue(issues.all { "Wrong" in it })
        assertEquals("integer", graph.returnFields("cards", "read", slot = 1)["points"])
        assertTrue(graph.returnFields("cards", "read", slot = 0).isEmpty())
        assertEquals(1, graph.warnings(1).size)
    }

    @Test fun listsAndMapsRespectExportIdentityEvenWithIdenticalShortNames() {
        val provider = facts("cards.lua", "export type Row = { points:Int } return {save=function(rows:Map<String,Row[]>) end}")
        val client = facts("main.lua", """
            import type "cards.Row" as Item
            import type "other.Row"
            local api=require('cards')
            local good:Map<String,Item[]> = {a={{points=1}}}
            local bad:Map<String,Row[]> = {a={{points=false}}}
            api.save(good)
            api.save(bad)
        """.trimIndent())
        val issues = graph(provider, client, facts("other.lua", cards)).warnings()
        assertEquals(issues.toString(), 2, issues.size)
        assertTrue("boolean" in issues[0])
        assertTrue("cards.Row" in issues[1] && "other.Row" in issues[1])
    }

    @Test fun recursiveTypesStayBoundedAndAreIndependentOfRuntimeAliases() {
        val provider = facts("tree.lua", "export type Node = { value:Int, next:Node? } return {}")
        val client = facts("main.lua", """
            import type "tree.Node"
            local t=require('tree')
            escape(t)
            local n: Node = {value=1,next={value='bad'}}
            local Node = {value=false}
            return Node.value
        """.trimIndent())
        val graph = graph(provider, client)
        assertTrue(graph.warnings().single().contains("Node.next.value"))
        graph.exclude("tree")
        assertTrue(graph.warnings().single().contains("tree.Node"))
    }
}
