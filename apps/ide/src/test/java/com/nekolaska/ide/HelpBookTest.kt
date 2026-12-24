package com.nekolaska.ide

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class HelpBookTest {
    private val repo = listOf(File("../.."), File(".")).first { it.resolve("ide/content").isDirectory }
    private val root = repo.resolve("ide/content/src/main/assets/res/doc")
    private val book = HelpBook { root.resolve(it).readText() }

    @Test fun generatedSectionsAndReaderLinksResolveOffline() {
        assertEquals(book.chapters.size, book.chapters.distinctBy { it.href }.size)
        Guide.entries.forEach { assertNotNull(book.lookup(it.file)) }
        assertNotNull(book.lookup("nelua_language.html#原生页面入口"))
        assertNotNull(book.lookup("nelua_language.html#独立-worker-模块"))
        assertTrue(book.html(book.lookup(Guide.LANGUAGE.file)!!).contains("href=\"nelua_language.html#原生页面入口\""))
        val links = Regex("""<a href="([^"]+)"""")
        for (chapter in book.chapters) {
            val html = book.html(chapter)
            assertFalse(html.contains("<script"))
            for (match in links.findAll(html)) {
                val href = match.groupValues[1]
                assertNotNull(href, book.lookup(href))
            }
        }
        assertNull(book.lookup("../nelua_language.html"))
        assertNull(book.lookup("nelua_language.html#missing"))
    }

    @Test fun copyUsesOriginalSourceAndHighlightsOnlyEscapedMarkup() {
        val example = """local x = "<script>&lt;😀"  -- 复制"""
        val escaped = example.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        val sample = HelpBook { """<h1>示例</h1><pre><code class="language-lua">$escaped</code></pre>""" }
        val page = sample.render(sample.chapters.first(), true, 0x123abc)
        assertEquals(listOf(example), page.snippets)
        assertFalse(page.html.contains("<script>"))
        assertTrue(page.html.contains("class=\"kw\""))
        assertTrue(page.html.contains("href=\"/copy/0/0\""))
        assertTrue(page.html.contains("--accent:#123abc"))
        assertTrue(page.html.contains("class=\"dark\""))
        val actual = book.chapters.map { book.render(it) }
        assertTrue(actual.any { it.snippets.any { source -> "loadlayout" in source } })
    }

    @Test fun everyApiPageHasAnUnambiguousStandaloneContract() {
        val catalog = org.json.JSONObject(repo.resolve("docs/ai/api.json").readText())
        val entries = book.chapters.filter { it.guide == Guide.API && it.anchor.isNotEmpty() }
        assertEquals(catalog.getJSONArray("apis").length(), entries.size)
        for (entry in entries) {
            val subset = AgentContract.extract(catalog, entry.anchor)!!
            val item = subset.getJSONArray("apis").getJSONObject(0)
            assertEquals(1, subset.getJSONObject("sources").length())
            val page = book.render(entry)
            assertEquals(item.getString("example"), page.snippets.single())
            assertTrue(page.html.contains("href=\"/contract\""))
        }
        assertNull(AgentContract.extract(catalog, "Task.launch"))
        assertEquals(Guide.API, book.search("Task.background").first().guide)
    }

    @Test fun literalSearchCoversCodeErrorsAndMarkupEntities() {
        assertTrue(book.search("MISSING module").any { it.title == "常见问题排查" })
        assertTrue(book.search("HTTP.GET 取消").first().title == "HTTP 请求与取消")
        assertTrue(book.search("ui.render({\"Column\"").any { it.guide == Guide.LANGUAGE })
        assertTrue(book.search("??").any { it.guide == Guide.AI })
        assertTrue(book.search(".*[invalid").isEmpty())
    }

    @Test fun snippetFindsBodyTermWhenFirstWordOnlyMatchesGuide() {
        val chapter = HelpBook.Chapter(Guide.LANGUAGE, "test", "测试",
            "前".repeat(120) + "😀" + "后".repeat(21) + "Http.get" + "尾".repeat(150))
        val fragment = chapter.excerpt("语言入门  http.GET")
        assertTrue(fragment.contains("Http.get"))
        assertTrue(fragment.startsWith("…😀"))
        assertEquals(fragment, fragment.toByteArray().decodeToString())
    }
}
