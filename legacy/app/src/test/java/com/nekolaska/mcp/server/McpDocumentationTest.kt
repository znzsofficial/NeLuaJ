package com.nekolaska.mcp.server

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.Socket

class McpDocumentationTest {
    @get:Rule val temporary = TemporaryFolder()

    private val assets = listOf(File("src/main/assets"), File("../../ide/content/src/main/assets"))
    private val readAsset: (String) -> String = { path ->
        assets.map { it.resolve(path) }.single { it.isFile }.readText(Charsets.UTF_8)
    }

    @Test fun realCatalogSearchFindsTitlesAndSectionContentWithTheInstalledLanguage() {
        val (_, backend) = fixture()
        val chinese = search(backend, "迁移指南").getJSONObject(0)
        val english = search(backend, "MIGRATION", "en").getJSONObject(0)
        assertEquals("migration", chinese.getString("docId"))
        assertEquals(chinese.getString("docId"), english.getString("docId"))
        assertEquals("zh", chinese.getString("language"))
        assertEquals("en", english.getString("language"))
        assertEquals("res/doc/migration_zh.html", chinese.getJSONObject("source").getString("asset"))
        assertEquals("res/doc/migration_en.html", english.getJSONObject("source").getString("asset"))
        assertEquals(listOf("en", "zh"), english.getJSONArray("availableLanguages").strings())

        val hit = search(backend, "coordinatorlayout　layout_anchor", "en").objects().first { it.getString("docId") == "module_loadlayout" }
        assertEquals("zh", hit.getString("language"))
        assertEquals(listOf("zh"), hit.getJSONArray("availableLanguages").strings())
        assertTrue(hit.getString("snippet").contains("layout_anchor"))
        val section = hit.getJSONObject("section")
        assertTrue(section.getString("title").contains("CoordinatorLayout"))
        val body = call(backend, "read_doc", JSONObject().put("docId", hit.getString("docId"))
            .put("language", hit.getString("language")).put("section", section.getInt("id")))
        assertEquals(section.getString("title"), body.getJSONObject("section").getString("title"))
        assertTrue(body.getString("text").contains("`layout_anchor` │"))

        val size = search(backend, "通用属性\u00a0layout_width").objects().first { it.getString("docId") == "layout_reference" }
        val dimensions = size.getJSONObject("section")
        assertEquals("尺寸", dimensions.getString("title"))
        assertTrue(dimensions.getJSONArray("parents").strings().any { it.contains("通用属性") })
        val parent = search(backend, "2. 通用属性").objects().first { it.getString("docId") == "layout_reference" }
        assertTrue("2. 通用属性" in parent.getJSONObject("section").getJSONArray("parents").strings())
        assertTrue(parent.getString("snippet").isNotBlank())

        val development = search(backend, "工程开发约定 setContentView").objects()
            .first { it.getString("docId") == "project_development" }
        val developmentArgs = JSONObject().put("docId", development.getString("docId"))
            .put("section", development.getJSONObject("section").getInt("id"))
        val developmentText = call(backend, "read_doc", developmentArgs).getString("text")
        assertTrue(developmentText.contains("activity.setContentView(res.layout.main)"))
        assertTrue(developmentText.contains("app/screen.lua"))
    }

    @Test fun browsePagesCoverAllInstalledHtmlAndMarkdownVariantsByStableId() {
        val (_, backend) = fixture()
        val sources = mutableSetOf<String>()
        val idsByLanguage = listOf("en", "zh").map { language ->
            val ids = mutableListOf<String>()
            var offset = 0
            do {
                val page = call(backend, "search_docs", JSONObject().put("language", language).put("offset", offset).put("limit", 6))
                val matches = page.getJSONArray("matches").objects()
                assertTrue(matches.size <= 6)
                ids.addAll(matches.map { it.getString("docId") })
                for (hit in matches) {
                    val source = hit.getJSONObject("source").getString("asset")
                    if (sources.add(source)) {
                        val article = call(backend, "read_doc", JSONObject().put("docId", hit.getString("docId"))
                            .put("language", hit.getString("language")))
                        assertEquals(source, article.getJSONObject("source").getString("asset"))
                        assertTrue(article.getInt("sectionCount") > 0)
                    }
                }
                assertEquals(!page.isNull("nextOffset"), page.getBoolean("truncated"))
                offset = page.optInt("nextOffset", -1)
                if (offset < 0) assertEquals(page.getInt("totalMatches"), ids.size)
            } while (offset >= 0)
            assertEquals(ids.distinct(), ids)
            ids
        }
        assertEquals(idsByLanguage.first(), idsByLanguage.last())
        assertTrue("luaj++" in idsByLanguage.first())
        val expected = assets.flatMap { it.resolve("res/doc").listFiles()!!.toList() }
            .filter { it.extension in listOf("html", "md") }
            .map { "res/doc/${it.name}" }.toSet()
        assertEquals(expected, sources)
    }

    @Test fun htmlSectionsKeepReadableTextAndReturnCatalogLinksSeparately() {
        val files = mapOf(
            MCP_AGENT_DOC_CATALOG to """
                # Catalog
                ## Guides
                - `res/doc/arrays.html`: Arrays and lists.
                - `res/doc/Guide_zh.html`: Chinese guide.
                - `res/doc/guide_en.html`: English guide.
                - `res/doc/details.md`: Markdown guide.
                - `res/doc/ignored.html`: A guide targeted only by ignored links.
            """.trimIndent(),
            "res/doc/arrays.html" to """
                <html lang="en"><head><title>Lists &amp; arrays</title></head><body>
                <nav>
                  <a HREF="Guide_zh.html#章节">Navigation caption</a>
                  <a href="arrays.html#self">Current page</a><a href="#ignored.html">Same-page anchor</a>
                  <a href="https://example.invalid/ignored.html">External</a><a href="./ignored.html">Relative path</a>
                  <a href="Ignored.html">Wrong case</a><a href="ignored.html?query">Query</a>
                  <a href="other.html">Unlisted</a><a href="doc.css">Stylesheet</a><a href="doc.js">Script</a>
                </nav><main>
                <h2>Quick example</h2><p>以下是数组与列表的快速示例，读取时请保留字符串内容与原始格式。 <code>List&lt;String&gt;</code> &quot;as is&quot;.</p>
                <p><a href='Guide_zh.html#other'>Chinese guide</a>
                  <a title='href="ignored.html"' href=guide_en.html>English guide</a>
                  <a data-href="ignored.html" href="details&#46;md">Details</a>.</p>
                <pre><code class="language-lua">if x &lt; 2 then
                  print(&quot;&#x1F642;&amp;lt;&quot;)
                end</code></pre>
                <!-- <a href="ignored.html">Comment</a> -->
                <script src="doc.js">/* Page styling <a href="ignored.html">Script</a> */</script>
                <style>/* Theme CSS */</style>
                <h2>Sequences</h2><ul><li>A</li><li>B</li></ul></main></body></html>
            """.trimIndent()
        )
        val opened = mutableListOf<String>()
        val (_, backend) = fixture { path -> opened.add(path); files.getValue(path) }
        val data = call(backend, "read_doc", JSONObject().put("docId", "arrays"))
        assertEquals("Lists & arrays", data.getString("title"))
        assertEquals("zh", data.getString("language")) // The synthetic HTML deliberately declares lang=en.
        assertEquals("text/plain", data.getString("mimeType"))
        assertEquals("text/html", data.getJSONObject("source").getString("mimeType"))
        assertEquals("UTF-8", data.getJSONObject("source").getString("charset"))
        assertEquals(listOf("Quick example", "Sequences"), data.getJSONArray("sections").objects().map { it.getString("title") })
        val text = data.getString("text")
        assertTrue(text.contains("`List<String>` \"as is\""))
        assertTrue(text.contains("```lua\nif x < 2 then\n  print(\"🙂&lt;\")\nend\n```"))
        assertTrue(text.contains("English guide"))
        assertFalse(text.contains("Navigation caption") || text.contains("Page styling") || text.contains("Theme CSS"))

        val related = data.getJSONArray("relatedDocs").objects()
        assertEquals(listOf("guide", "guide", "details"), related.map { it.getString("docId") })
        assertEquals(listOf("res/doc/Guide_zh.html", "res/doc/guide_en.html", "res/doc/details.md"),
            related.map { it.getString("asset") })
        assertEquals(listOf("zh", "en"), related.take(2).map { it.getString("language") })
        assertFalse(related.last().has("language"))
        assertEquals(listOf(MCP_AGENT_DOC_CATALOG, "res/doc/arrays.html"), opened)
    }

    @Test fun realLoadlayoutGuideExposesRelatedDocsWithoutNavigationText() {
        val (_, backend) = fixture()
        val guide = call(backend, "read_doc", JSONObject().put("docId", "module_loadlayout").put("section", 1))
        val related = guide.getJSONArray("relatedDocs").objects().associateBy { it.getString("docId") }
        val reference = related.getValue("layout_reference")
        assertEquals("res/doc/layout_reference.html", reference.getString("asset"))
        assertEquals("res/doc/layout_style.html", related.getValue("layout_style").getString("asset"))
        assertTrue(guide.getString("text").contains("布局 style / theme"))
        assertFalse(guide.getString("text").contains("相关文档"))

        val target = call(backend, "read_doc", JSONObject().put("docId", reference.getString("docId")))
        assertEquals(reference.getString("asset"), target.getJSONObject("source").getString("asset"))
        assertEquals("zh", target.getString("language"))
    }

    @Test fun sectionContinuationPreservesUnicodeAndMarkdownExamples() {
        val files = mapOf(
            MCP_AGENT_DOC_CATALOG to "# Catalog\n\n## Guides\n\n- `res/doc/sample.md`: A guide.",
            "res/doc/sample.md" to "# Notes\n\nab🙂cd\n\n## Code\n\n```text\n## Literal example\n```\n"
        )
        val (_, backend) = fixture(files::getValue)
        val args = JSONObject().put("docId", "sample")
        val first = call(backend, "read_doc", args.put("maxChars", 3))
        assertEquals("text/markdown", first.getString("mimeType"))
        assertEquals(0, first.getJSONArray("relatedDocs").length())
        assertEquals("ab", first.getString("text"))
        assertTrue(first.getBoolean("truncated"))
        assertEquals(2, first.getInt("nextOffset"))
        assertEquals(2, first.getInt("nextSection"))
        assertEquals(2, first.getJSONArray("sections").length())
        assertTrue(backend.call("read_doc", args.put("offset", 3)).getBoolean("isError"))
        args.remove("maxChars")
        val tail = call(backend, "read_doc", args.put("section", 1).put("offset", first.getInt("nextOffset")))
        assertEquals("ab🙂cd", first.getString("text") + tail.getString("text"))
        assertTrue(tail.isNull("nextOffset"))
        assertFalse(tail.getBoolean("truncated"))
        val code = call(backend, "read_doc", args.put("section", first.getInt("nextSection")).put("offset", 0))
        assertEquals("```text\n## Literal example\n```", code.getString("text"))
        assertTrue(code.isNull("nextSection"))
    }

    @Test fun documentationUsesOnlyCatalogIdsAndKeepsLegacyResourcesAndProjectReads() {
        val opened = mutableListOf<String>()
        val (scope, backend) = fixture { path -> opened.add(path); readAsset(path) }
        for (other in listOf("unlisted", "res/doc/layout_ai.md", "doc.js")) {
            assertTrue(backend.call("read_doc", JSONObject().put("docId", other)).getBoolean("isError"))
        }
        val projectArgs = JSONObject().put("path", "res/doc/layout_ai.md")
        assertTrue(backend.call("read_doc", projectArgs).getBoolean("isError"))
        assertTrue(backend.call("search_docs", JSONObject().put("projectHandle", scope.handle)).getBoolean("isError"))
        assertEquals(listOf(MCP_AGENT_DOC_CATALOG), opened)

        val local = scope.resolve(projectArgs.getString("path")).toFile()
        requireNotNull(local.parentFile).mkdirs()
        local.writeText("Project-owned file", Charsets.UTF_8)
        assertTrue(backend.call("read_file", projectArgs).getBoolean("isError"))
        val projectFile = call(backend, "read_file", projectArgs.put("projectHandle", scope.handle))
        assertEquals("Project-owned file", projectFile.getString("text"))
        assertEquals(listOf("neluaj://docs/agent", "neluaj://docs/layout"), backend.resources().objects().map { it.getString("uri") })
        for ((uri, path) in listOf("neluaj://docs/agent" to MCP_AGENT_DOC_CATALOG, "neluaj://docs/layout" to "res/doc/layout_ai.md")) {
            val content = backend.readResource(uri).getJSONArray("contents").getJSONObject(0)
            assertEquals("text/markdown", content.getString("mimeType"))
            assertEquals(readAsset(path), content.getString("text"))
        }
        assertEquals("res/doc/layout_ai.md", call(backend, "read_doc", JSONObject().put("docId", "layout_ai"))
            .getJSONObject("source").getString("asset"))
        scope.revoke()
        val revoked = backend.call("search_docs", JSONObject())
        assertTrue(revoked.getBoolean("isError"))
        assertEquals("SCOPE_REVOKED", revoked.getJSONObject("structuredContent").getJSONObject("error").getString("code"))
    }

    @Test fun loopbackDiscoversReadOnlyToolsAndUsesTheExistingTokenSetting() {
        val (_, backend) = fixture()
        val token = "0123456789abcdef0123456789abcdef"
        for (requireToken in listOf(true, false)) {
            val host = McpServerHost(token, backend, port = 0, requireToken = requireToken)
            host.start()
            try {
                val auth = token.takeIf { requireToken }
                val list = result(post(host, "tools/list", JSONObject(), auth)).getJSONArray("tools").objects()
                for (tool in list.filter { it.getString("name") in listOf("search_docs", "read_doc") }.also { assertEquals(2, it.size) }) {
                    assertTrue(tool.getJSONObject("annotations").getBoolean("readOnlyHint"))
                    assertFalse(tool.getJSONObject("inputSchema").getJSONObject("properties").has("projectHandle"))
                }
                val search = JSONObject().put("name", "search_docs").put("arguments",
                    JSONObject().put("query", "xTask 取消").put("language", "zh"))
                if (requireToken) assertTrue(post(host, "tools/call", search, null).startsWith("HTTP/1.1 401"))
                val hit = result(post(host, "tools/call", search, auth)).getJSONObject("structuredContent")
                    .getJSONArray("matches").objects().first { it.getString("docId") == "xtask" }
                val read = JSONObject().put("name", "read_doc").put("arguments", JSONObject()
                    .put("docId", hit.getString("docId")).put("language", hit.getString("language"))
                    .put("section", hit.getJSONObject("section").getInt("id")).put("maxChars", 24))
                val response = result(post(host, "tools/call", read, auth))
                assertFalse(response.getBoolean("isError"))
                val document = response.getJSONObject("structuredContent")
                assertEquals("zh", document.getString("language"))
                read.getJSONObject("arguments").put("offset", document.getInt("nextOffset")).put("maxChars", MAX_DOC_READ_CHARS)
                val tail = result(post(host, "tools/call", read, auth)).getJSONObject("structuredContent")
                assertTrue(tail.isNull("nextOffset"))
                assertTrue((document.getString("text") + tail.getString("text")).contains("job.cancel()"))
            } finally { host.stop() }
        }
    }

    private fun fixture(document: (String) -> String = readAsset): Pair<McpProjectRegistry, McpProjectBackend> {
        val scope = McpProjectRegistry(temporary.newFolder().canonicalPath, false)
        val backend = McpProjectBackend(scope, temporary.newFolder().canonicalPath, { _, _, _ -> error("Read-only fixture") }, document)
        return scope to backend
    }

    private fun search(backend: McpProjectBackend, query: String, language: String? = null) =
        call(backend, "search_docs", JSONObject().put("query", query).put("language", language)).getJSONArray("matches")

    private fun call(backend: McpProjectBackend, name: String, args: JSONObject): JSONObject {
        val reply = backend.call(name, args)
        assertFalse(reply.toString(), reply.getBoolean("isError"))
        return reply.getJSONObject("structuredContent")
    }

    private fun JSONArray.objects() = (0 until length()).map(::getJSONObject)
    private fun JSONArray.strings() = (0 until length()).map(::getString)

    private fun post(host: McpServerHost, method: String, params: JSONObject, token: String?): String {
        val body = JSONObject().put("jsonrpc", "2.0").put("id", 1).put("method", method).put("params", params).toString()
        val bytes = body.toByteArray(Charsets.UTF_8)
        val auth = token?.let { "Authorization: Bearer $it\r\n" }.orEmpty()
        val headers = "POST /mcp HTTP/1.1\r\nHost: 127.0.0.1:${host.getPort()}\r\n$auth" +
            "Content-Type: application/json\r\nAccept: application/json, text/event-stream\r\n" +
            "MCP-Protocol-Version: ${McpProtocolAdapter.VERSION}\r\nContent-Length: ${bytes.size}\r\n\r\n"
        return Socket("127.0.0.1", host.getPort()).use { socket ->
            socket.soTimeout = 4000
            socket.getOutputStream().write(headers.toByteArray(Charsets.UTF_8) + bytes)
            socket.getInputStream().readBytes().toString(Charsets.UTF_8)
        }
    }

    private fun result(response: String): JSONObject {
        assertTrue(response, response.startsWith("HTTP/1.1 200"))
        return JSONObject(response.substringAfter("\r\n\r\n")).getJSONObject("result")
    }
}
