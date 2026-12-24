package com.nekolaska.mcp.server

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.luaj.LuaValue
import org.luaj.lib.jse.JsePlatform
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.nio.file.Paths
import java.nio.file.StandardOpenOption.APPEND

class McpProjectWorkflowTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun crossFileWorkflowUsesFewerCallsAndReturnsLessDataWithRanges() {
        val legacy = workflow("legacy", compact = false)
        val compact = workflow("ranges", compact = true)
        assertEquals(5, legacy.calls)
        assertEquals(4, compact.calls)
        assertTrue("Expected a smaller response: $legacy vs $compact", compact.bytes < legacy.bytes / 4)
        println("Cross-file MCP workflow: paths/full $legacy; hits/ranges $compact")
    }

    private data class Totals(val calls: Int, val bytes: Int)

    private fun workflow(name: String, compact: Boolean): Totals {
        val base = temporary.newFolder(name).toPath().toRealPath()
        val root = Files.createDirectory(base.resolve("project"))
        val storage = base.resolve("history").toString()
        val scope = McpProjectRegistry(root.toString(), true)
        val layoutPath = "res/layout/card.lua"
        val layout = scope.resolve(layoutPath)
        Files.createDirectories(layout.parent)
        val padding = "-- Unrelated configuration in a different part of the file.\n".repeat(160)
        val source = padding + "return {TextView,\n  text='TITLE_LABEL', textSzie='16sp'\n}\n"
        Files.writeString(layout, source)
        Files.writeString(scope.resolve("main.lua"), padding + "local card = require('res.layout.card')\n-- TITLE_LABEL binding\nreturn card\n")

        val backend = patchingBackend(scope, storage)
        val host = McpServerHost("", if (compact) backend else pathsOnly(backend), port = 0, requireToken = false)
        host.start()
        try {
            val client = Client(host.getPort())
            val project = client.tool("project_info", JSONObject()).getString("projectHandle")
            fun scoped() = JSONObject().put("projectHandle", project)
            client.resetTotals()
            val search = client.tool("search_files", scoped().put("query", "TITLE_LABEL").put("content", true))
            val paths = search.getJSONArray("paths")
            assertEquals(listOf("main.lua", layoutPath), (0 until paths.length()).map(paths::getString))
            val reads = if (compact) {
                val matches = search.getJSONArray("matches")
                val requests = JSONArray()
                for (index in 0 until matches.length()) {
                    val match = matches.getJSONObject(index)
                    val line = match.getJSONArray("hits").getJSONObject(0).getInt("line")
                    requests.put(JSONObject().put("path", match.getString("path")).put("startLine", line - 1).put("endLine", line + 1))
                }
                client.tool("read_files", scoped().put("files", requests)).getJSONArray("files")
            } else JSONArray().apply {
                for (index in 0 until paths.length()) put(client.tool("read_file", scoped().put("path", paths.getString(index))))
            }
            assertTrue(reads.getJSONObject(0).getString("text").contains("require('res.layout.card')"))
            val readLayout = reads.getJSONObject(1)
            val oldLine = readLayout.getString("text").lineSequence().single { it.contains("textSzie") }
            val newLine = oldLine.replace("textSzie", "textSize")
            fun patchArgs(id: String, version: String, from: String, to: String) = scoped().put("path", layoutPath)
                .put("requestId", id).put("expectedVersion", version)
                .put("patch", "<<<<<<< SEARCH\n$from\n=======\n$to\n>>>>>>> REPLACE")

            val oldVersion = readLayout.getString("version")
            val patched = client.tool("apply_patch", patchArgs("correct-size", oldVersion, oldLine, newLine))
            assertEquals("committed", patched.getString("outcome"))
            val checked = client.tool("layout_check", scoped().put("path", layoutPath))
            assertTrue(checked.getBoolean("complete"))
            assertEquals(0, checked.getJSONArray("diagnostics").length())
            assertEquals(source.replace("textSzie", "textSize"), Files.readString(layout))
            assertNotEquals(oldVersion, checked.getString("version"))
            val totals = client.totals()

            // A change outside the read range must still invalidate the version of the whole file.
            val line = source.lineSequence().indexOf(oldLine) + 1
            val latest = client.tool("read_file", scoped().put("path", layoutPath).put("startLine", line).put("endLine", line))
            val version = latest.getString("version")
            assertEquals(checked.getString("version"), version)
            assertEquals("$newLine\n", latest.getString("text"))
            Files.writeString(layout, "-- Concurrent change outside the range\n", APPEND)
            val conflict = client.tool("apply_patch", patchArgs("stale-size", version, newLine, oldLine), error = true)
            assertEquals("CONFLICT", conflict.getJSONObject("error").getString("code"))
            assertTrue(Files.readString(layout).contains(newLine))
            return totals
        } finally {
            host.stop()
        }
    }

    // Both workflows use the real patch parser and scoped native publication, without an Activity.
    private fun patchingBackend(scope: McpProjectRegistry, storage: String): McpProjectBackend {
        val script = sequenceOf("src/main/assets", "legacy/app/src/main/assets")
            .map { Paths.get(it, "mods/agent/PatchEngine.lua") }.first { Files.isRegularFile(it) }
        val patch = JsePlatform.sandboxGlobals().load(Files.readString(script), "@PatchEngine").call().get("applyPatch")
        val files = scope.fileBackend(storage)
        return McpProjectBackend(scope, storage, { name, args, _ ->
            check(name == "apply_patch")
            val id = args.getString("requestId")
            val path = scope.resolve(args.getString("path"))
            val token = files.tryAcquire(id)
            check(token.isNotEmpty())
            try {
                val before = JSONObject(files.observe(path.toString())).getString("text")
                val changed = patch.invoke(LuaValue.varargsOf(arrayOf(LuaValue.valueOf(before), LuaValue.valueOf(args.getString("patch")))))
                check(!changed.arg1().isnil()) { changed.arg(2).tojstring() }
                val operation = JSONObject().put("kind", "write").put("path", path.toString()).put("content", changed.checkjstring(1))
                val expected = JSONObject().put("path", path.toString()).put("version", args.getString("expectedVersion"))
                val transaction = JSONObject().put("transactionId", id).put("scopeId", scope.projectRoot)
                    .put("operation", operation).put("expected", JSONArray().put(expected))
                JSONObject(files.execute(token, storage, transaction.toString()))
            } finally { files.release(token) }
        }, { "docs" })
    }

    // Project the previous search wire shape; run the same patch and check on both sides.
    private fun pathsOnly(backend: McpProjectBackend) = object : McpProtocolAdapter.Backend by backend {
        override fun callWithRequestId(requestId: Any, name: String, args: JSONObject): JSONObject {
            val result = backend.callWithRequestId(requestId, name, args)
            if (name == "search_files") {
                val data = result.getJSONObject("structuredContent")
                data.remove("matches")
                data.remove("matchesTruncated")
                result.getJSONArray("content").getJSONObject(0).put("text", data.toString())
            }
            return result
        }
    }

    private class Client(private val port: Int) {
        private var id = 0
        private var calls = 0
        private var bytes = 0

        fun totals() = Totals(calls, bytes)
        fun resetTotals() { calls = 0; bytes = 0 }

        fun tool(name: String, args: JSONObject, error: Boolean = false): JSONObject {
            val request = JSONObject().put("jsonrpc", "2.0").put("id", ++id).put("method", "tools/call")
                .put("params", JSONObject().put("name", name).put("arguments", args))
            val connection = URL("http://127.0.0.1:$port/mcp").openConnection() as HttpURLConnection
            try {
                connection.requestMethod = "POST"
                connection.setRequestProperty("MCP-Protocol-Version", McpProtocolAdapter.VERSION)
                connection.setRequestProperty("Content-Type", "application/json")
                connection.setRequestProperty("Accept", "application/json, text/event-stream")
                connection.connectTimeout = 3_000
                connection.readTimeout = 5_000
                connection.doOutput = true
                connection.outputStream.use { it.write(request.toString().toByteArray(Charsets.UTF_8)) }
                assertEquals(200, connection.responseCode)
                val body = connection.inputStream.use { it.readBytes() }
                calls++
                bytes += body.size
                val result = JSONObject(body.toString(Charsets.UTF_8)).getJSONObject("result")
                assertEquals(result.toString(), error, result.getBoolean("isError"))
                return result.getJSONObject("structuredContent")
            } finally { connection.disconnect() }
        }
    }
}
