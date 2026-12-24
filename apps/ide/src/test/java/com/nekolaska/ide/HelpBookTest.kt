package com.nekolaska.ide

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class HelpBookTest {
    private val repo = listOf(File("../.."), File(".")).first { it.resolve("ide/content").isDirectory }
    private val root = repo.resolve("apps/ide/src/main/assets/res/doc")
    private val book by lazy { HelpBook { root.resolve(it).readText() } }

    private fun links(chapter: HelpBook.Chapter) = chapter.blocks.flatMap { block ->
        when (block) {
            is HelpBook.Text -> block.runs
            is HelpBook.Table -> block.rows.flatten().flatten()
            is HelpBook.Code -> emptyList()
        }
    }.mapNotNull { it.href }

    @Test fun generatedSectionsAndReaderLinksResolveOffline() {
        assertEquals(book.chapters.size, book.chapters.distinctBy { it.href }.size)
        Guide.entries.forEach { assertNotNull(book.lookup(it.file)) }
        assertNotNull(book.lookup("nelua_language.html#原生页面入口"))
        assertNotNull(book.lookup("nelua_language.html#独立-worker-模块"))
        assertTrue("nelua_language.html#原生页面入口" in links(book.lookup(Guide.LANGUAGE.file)!!))
        for (chapter in book.chapters) {
            for (href in links(chapter)) assertNotNull(href, book.lookup(href))
        }
        assertNull(book.lookup("../nelua_language.html"))
        assertNull(book.lookup("nelua_language.html#missing"))
    }

    @Test fun nativeBlocksPreserveFormattingTableHeaderAndCopySource() {
        val assets = mutableListOf<String>()
        val sample = HelpBook { file ->
            assets += file
            """{"version":1,"chapters":[{"anchor":"","title":"示例","blocks":[
                {"type":"text","style":"item","prefix":"1. ","runs":[
                    {"text":"Http.","bold":true},{"text":"get","italic":true,"code":true}]},
                {"type":"table","rows":[[[{"text":"接口"}]],[[{"text":"文档","href":"nelua_api.html"}]]]},
                {"type":"code","language":"lua","source":"local x = \"<script>&lt;😀\"  -- 复制\n"}
            ]}]}"""
        }
        assertEquals(Guide.entries.map { it.file.removeSuffix(".html") + ".json" }, assets)
        val chapter = sample.chapters.first()
        assertEquals(3, chapter.blocks.size)
        assertEquals(HelpBook.Text(listOf(HelpBook.Run("Http.", bold = true),
            HelpBook.Run("get", italic = true, code = true)), "item", "1. "), chapter.blocks[0])
        val rows = (chapter.blocks[1] as HelpBook.Table).rows
        assertEquals(HelpBook.Run("接口"), rows.first().single().single())
        assertEquals(HelpBook.Run("文档", href = Guide.API.file), rows.last().single().single())
        assertEquals(HelpBook.Code("lua", "local x = \"<script>&lt;😀\"  -- 复制\n"), chapter.blocks[2])
        assertEquals(sample.chapters, sample.search("Http.get 接口 文档 &lt;😀"))
    }

    @Test fun everyApiPageHasAnUnambiguousStandaloneContract() {
        val catalog = org.json.JSONObject(repo.resolve("docs/ai/api.json").readText())
        val entries = book.chapters.filter { it.guide == Guide.API && it.anchor.isNotEmpty() }
        assertEquals(catalog.getJSONArray("apis").length(), entries.size)
        for (entry in entries) {
            val subset = AgentContract.extract(catalog, entry.anchor)!!
            val item = subset.getJSONArray("apis").getJSONObject(0)
            assertEquals(1, subset.getJSONObject("sources").length())
            assertEquals(item.getString("example"), entry.blocks.filterIsInstance<HelpBook.Code>().single().source)
        }
        assertNull(AgentContract.extract(catalog, "Task.launch"))
        assertEquals(Guide.API, book.search("Task.background").first().guide)
    }

    @Test fun literalSearchCoversCodeAndErrors() {
        assertTrue(book.chapters.any { ch -> ch.blocks.any { it is HelpBook.Code && "loadlayout" in it.source } })
        assertTrue(book.search("MISSING module").any { it.title == "常见问题排查" })
        assertTrue(book.search("HTTP.GET 取消").first().title == "HTTP 请求与取消")
        assertTrue(book.search("ui.render({\"Column\"").any { it.guide == Guide.LANGUAGE })
        assertTrue(book.search("??").any { it.guide == Guide.AI })
        assertTrue(book.search(".*[invalid").isEmpty())
    }

    @Test fun snippetFindsBodyTermWhenFirstWordOnlyMatchesGuide() {
        val body = "前".repeat(120) + "😀" + "后".repeat(21) + "Http.get" + "尾".repeat(150)
        val chapter = HelpBook.Chapter(Guide.LANGUAGE, "test", "测试", listOf(HelpBook.Text(listOf(HelpBook.Run(body)))))
        val fragment = chapter.excerpt("语言入门  http.GET")
        assertTrue(fragment.contains("Http.get"))
        assertTrue(fragment.startsWith("…😀"))
        assertEquals(fragment, fragment.toByteArray().decodeToString())
    }
}
