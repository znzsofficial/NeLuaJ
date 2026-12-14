package com.nekolaska.mcp.server

import com.nekolaska.io.createReplacementDirectory
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.util.Base64

class McpProjectBackendTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun projectBoundaryAndRevocation() {
        val root = Files.createTempDirectory("mcp-scope")
        val scope = McpProjectRegistry(root.toString(), false)
        assertEquals(root.resolve("a.lua"), scope.resolve("a.lua"))
        for (path in listOf("../secret", "/tmp/secret", "a/../../secret", "C:/secret", "a\\secret")) {
            assertTrue(path, runCatching { scope.resolve(path) }.isFailure)
        }
        assertTrue(runCatching { scope.authorize(scope.handle, true) }.isFailure)
        scope.revoke()
        assertTrue(runCatching { scope.resolve("a.lua") }.isFailure)
    }

    @Test fun readVersionsAndConditionalArgumentsReachSharedFacade() {
        val root = Files.createTempDirectory("mcp-files")
        Files.write(root.resolve("main.lua"), "print('hello')".toByteArray())
        val scope = McpProjectRegistry(root.toString(), true)
        var received: JSONObject? = null
        val backend = McpProjectBackend(scope, Files.createTempDirectory("mcp-history").toString(), { _, args, _ ->
            received = args
            JSONObject().put("outcome", "rejected").put("error", "CONFLICT")
        }, { "docs" })
        val args = JSONObject().put("projectHandle", scope.handle).put("path", "main.lua")
        val read = backend.call("read_file", args)
        assertFalse(read.getBoolean("isError"))
        val content = read.getJSONObject("structuredContent")
        assertEquals("main.lua", content.getString("path"))
        assertEquals(64, content.getString("version").length)
        val write = backend.call("append_file", JSONObject(args.toString()).put("requestId", "once")
            .put("expectedVersion", content.getString("version")).put("content", "\n"))
        assertTrue(write.getBoolean("isError"))
        assertEquals(content.getString("version"), received!!.getString("expectedVersion"))
        assertFalse(received!!.has("projectHandle"))
        assertEquals("print('hello')", String(Files.readAllBytes(root.resolve("main.lua"))))
    }

    @Test fun readOnlyCannotInvokeOrListMutationTools() {
        val scope = McpProjectRegistry(Files.createTempDirectory("mcp-readonly").toString(), false)
        val backend = McpProjectBackend(scope, Files.createTempDirectory("mcp-history").toString(), { _, _, _ -> error("Must not execute") }, { "docs" })
        assertFalse(backend.tools().toString().contains("append_file"))
        assertTrue(backend.call("append_file", JSONObject().put("projectHandle", scope.handle)).getBoolean("isError"))
        assertTrue(backend.call("read_file", JSONObject().put("projectHandle", "wrong").put("path", "file")).getBoolean("isError"))
        assertTrue(backend.call("server_info", JSONObject().put("unknown", true)).getBoolean("isError"))
    }

    @Test fun originalRequestLookupIsScopedAndDoesNotReplayTheWrite() {
        val base = temporary.root.toPath().toRealPath()
        val scope = McpProjectRegistry(Files.createDirectory(base.resolve("project")).toString(), true)
        val storage = base.resolve("history").toString()
        fun backend(project: McpProjectRegistry) = McpProjectBackend(project, storage,
            { _, _, _ -> error("Lookup must not dispatch a write") }, { "docs" })
        val subject = backend(scope)
        fun args(key: String, value: String, project: McpProjectRegistry = scope) =
            JSONObject().put("projectHandle", project.handle).put(key, value)
        fun lookup(request: JSONObject) = successful(subject.call("get_transaction", request))
        val requestId = "original write"
        val original = args("requestId", requestId)
        assertFalse(lookup(original).getBoolean("found"))
        assertFalse(Files.exists(base.resolve("history")))
        assertTrue(subject.call("get_transaction", JSONObject().put("projectHandle", scope.handle)).getBoolean("isError"))
        assertTrue(subject.call("get_transaction", args("requestId", requestId).put("transactionId", "both")).getBoolean("isError"))

        val files = scope.fileBackend(storage)
        val path = scope.resolve("new.lua")
        val token = files.tryAcquire(requestId)
        val interruptedTx = try {
            val reserved = JSONObject(files.beginExternal(token, storage, scope.projectRoot, requestId, "{}"))
            val tx = reserved.getString("transactionId")
            val pending = lookup(original)
            assertEquals("pending", pending.getString("status"))
            assertEquals(tx, pending.getString("transactionId"))
            assertFalse(Files.exists(path))

            val version = JSONObject(files.observe(path.toString())).getString("version")
            val operation = JSONObject().put("kind", "write").put("path", path.toString()).put("content", "return 1")
            val expected = JSONObject().put("path", path.toString()).put("version", version)
            val transaction = JSONObject().put("transactionId", tx).put("scopeId", scope.projectRoot)
                .put("operation", operation).put("expected", JSONArray().put(expected))
            assertEquals("committed", JSONObject(files.execute(token, storage, transaction.toString())).getString("outcome"))
            val saved = lookup(original)
            assertEquals("committed", saved.getString("outcome"))
            assertEquals(tx, saved.getString("transactionId"))
            assertEquals(saved.toString(), lookup(args("transactionId", tx)).toString())
            assertEquals("return 1", Files.readString(path))

            val other = McpProjectRegistry(Files.createDirectory(base.resolve("other-project")).toString(), false)
            val otherBackend = backend(other)
            assertFalse(successful(otherBackend.call("get_transaction", args("requestId", requestId, other))).getBoolean("found"))
            assertTrue(otherBackend.call("get_transaction", args("transactionId", tx, other)).getBoolean("isError"))

            JSONObject(files.beginExternal(token, storage, scope.projectRoot, "interrupted", "{}"))
                .getString("transactionId")
        } finally {
            files.release(token)
        }
        assertEquals("interrupted", lookup(args("requestId", "interrupted")).getString("status"))
        assertFalse(lookup(args("transactionId", interruptedTx)).getBoolean("found"))
        scope.revoke()
        assertTrue(subject.call("get_transaction", original).getBoolean("isError"))
    }

    @Test fun renewingCannotGrantASameNameReplacement() {
        val base = temporary.root.toPath().toRealPath()
        val root = Files.createDirectory(base.resolve("project"))
        val old = McpProjectRegistry(root.toString(), false)
        val renewed = checkNotNull(old.renewAuthorization())
        assertNotEquals(old.handle, renewed.handle)
        old.revoke()
        assertTrue(renewed.isActive())

        val replacement = createReplacementDirectory(root)
        Files.writeString(replacement.resolve("main.lua"), "new content")
        Files.move(root, base.resolve("old"))
        Files.move(replacement, root)
        assertNull(renewed.renewAuthorization())
        assertFalse(renewed.isActive())
        val backend = McpProjectBackend(renewed, base.resolve("history").toString(), { _, _, _ -> error("Must not execute") }, { "docs" })
        val read = backend.call("read_file", JSONObject().put("projectHandle", renewed.handle).put("path", "main.lua"))
        assertTrue(read.getBoolean("isError"))
        assertEquals("SCOPE_REVOKED", read.getJSONObject("structuredContent").getJSONObject("error").getString("code"))
    }

    @Test fun deleteDispatchDoesNotDependOnCurrentFileType() {
        val base = temporary.root.toPath().toRealPath()
        val root = Files.createDirectory(base.resolve("project"))
        Files.createDirectory(root.resolve("subdir"))
        val scope = McpProjectRegistry(root.toString(), true)
        val calls = mutableListOf<String>()
        val backend = McpProjectBackend(scope, base.resolve("history").toString(), { name, _, _ ->
            calls.add(name)
            JSONObject().put("outcome", "committed")
        }, { "docs" })
        val args = JSONObject().put("projectHandle", scope.handle).put("path", "subdir")
            .put("requestId", "delete-subdir").put("expectedVersion", "initial")
        assertFalse(backend.call("delete_path", args).getBoolean("isError"))
        Files.delete(root.resolve("subdir"))
        assertFalse(backend.call("delete_path", args).getBoolean("isError"))
        assertEquals(listOf("delete_path", "delete_path"), calls)
    }

    @Test fun readRangesPreserveLineEndingsAndTheLegacyWholeFileVersion() {
        val fixture = readFixture()
        val source = "local text = '猫🙂'\r\n\r\nreturn text\r-- end\n"
        Files.writeString(fixture.scope.resolve("main.lua"), source)
        val args = fixture.args().put("path", "main.lua")
        val full = successful(fixture.backend.call("read_file", args))
        assertEquals(source, full.getString("text"))
        assertArrayEquals(source.toByteArray(), Base64.getDecoder().decode(full.getString("contentBase64")))
        assertFalse(full.has("lineCount"))

        val slice = successful(fixture.backend.call("read_file", args.put("startLine", 2).put("endLine", 3)))
        assertEquals("\r\nreturn text\r", slice.getString("text"))
        assertEquals(2, slice.getInt("startLine"))
        assertEquals(3, slice.getInt("endLine"))
        assertEquals(4, slice.getInt("lineCount"))
        assertEquals(full.getString("version"), slice.getString("version"))
        assertFalse(slice.has("contentBase64"))

        args.remove("endLine")
        val tail = successful(fixture.backend.call("read_file", args.put("startLine", 4)))
        assertEquals("-- end\n", tail.getString("text"))
        val pastEnd = successful(fixture.backend.call("read_file", args.put("startLine", 5)))
        assertEquals("", pastEnd.getString("text"))
        assertTrue(pastEnd.isNull("startLine") && pastEnd.isNull("endLine"))
        assertEquals(full.getString("version"), pastEnd.getString("version"))

        assertTrue(fixture.backend.call("read_file", args.put("endLine", 4)).getBoolean("isError"))
        args.remove("startLine")
        args.remove("endLine")
        val text = successful(fixture.backend.call("read_file", args.put("format", "text")))
        assertEquals(source, text.getString("text"))
        assertFalse(text.has("contentBase64"))
    }

    @Test fun binaryAndNonFileReadsKeepTheirLegacyRepresentations() {
        val fixture = readFixture()
        val bytes = byteArrayOf(0xff.toByte(), 1, 2)
        Files.write(fixture.scope.resolve("image.bin"), bytes)
        Files.createDirectory(fixture.scope.resolve("subdir"))
        val args = fixture.args().put("path", "image.bin")
        val binary = successful(fixture.backend.call("read_file", args))
        assertFalse(binary.has("text"))
        assertArrayEquals(bytes, Base64.getDecoder().decode(binary.getString("contentBase64")))
        val textError = fixture.backend.call("read_file", args.put("startLine", 1))
        assertTrue(textError.getBoolean("isError"))
        assertEquals("NOT_UTF8", textError.getJSONObject("structuredContent").getJSONObject("error").getString("code"))

        args.remove("startLine")
        val missing = successful(fixture.backend.call("read_file", args.put("path", "missing.lua")))
        assertEquals("missing", missing.getString("kind"))
        assertEquals(64, missing.getString("version").length)
        val directory = successful(fixture.backend.call("read_file", args.put("path", "subdir")))
        assertEquals("dir", directory.getString("kind"))
        assertFalse(directory.has("manifest") || directory.has("text") || directory.has("contentBase64"))
    }

    @Test fun batchReadsAreOrderedAndReportPerFileErrorsWithoutDiscardingSuccesses() {
        val fixture = readFixture()
        Files.writeString(fixture.scope.resolve("main.lua"), "one\ntwo\nthree\n")
        Files.write(fixture.scope.resolve("image.bin"), byteArrayOf(0xff.toByte()))
        Files.createDirectory(fixture.scope.resolve("subdir"))
        val requests = JSONArray().put(JSONObject().put("path", "main.lua").put("startLine", 2).put("endLine", 2))
            .put(JSONObject().put("path", "../other.lua"))
            .put(JSONObject().put("path", "missing.lua"))
            .put(JSONObject().put("path", "image.bin").put("format", "base64"))
            .put(JSONObject().put("path", "subdir"))
            .put(JSONObject().put("path", "main.lua").put("startLine", "2"))
            .put(JSONObject().put("path", "main.lua"))
        val args = fixture.args().put("files", requests)
        val data = successful(fixture.backend.call("read_files", args))
        val files = data.getJSONArray("files")
        assertEquals(requests.length(), files.length())
        assertEquals("two\n", files.getJSONObject(0).getString("text"))
        assertEquals("../other.lua", files.getJSONObject(1).getString("path"))
        assertTrue(files.getJSONObject(1).has("error"))
        assertEquals("NOT_FOUND", files.getJSONObject(2).getJSONObject("error").getString("code"))
        assertEquals("/w==", files.getJSONObject(3).getString("contentBase64"))
        assertEquals("NOT_FILE", files.getJSONObject(4).getJSONObject("error").getString("code"))
        assertTrue(files.getJSONObject(5).has("error"))
        assertEquals("one\ntwo\nthree\n", files.getJSONObject(6).getString("text"))
        assertEquals(files.getJSONObject(0).getString("version"), files.getJSONObject(6).getString("version"))
        assertFalse(data.getBoolean("truncated"))
        assertTrue(fixture.backend.call("read_files", args.put("projectHandle", "other")).getBoolean("isError"))
    }

    @Test fun aBatchDoesNotExceedItsPayloadBudgetAndCanStillReturnLaterSmallFiles() {
        val fixture = readFixture()
        val big = "x".repeat(140 * 1024)
        Files.writeString(fixture.scope.resolve("a.lua"), big)
        Files.writeString(fixture.scope.resolve("b.lua"), big)
        Files.writeString(fixture.scope.resolve("c.lua"), "return 3")
        val requests = JSONArray(listOf("a.lua", "b.lua", "c.lua").map { JSONObject().put("path", it) })
        val args = fixture.args().put("files", requests)
        val data = successful(fixture.backend.call("read_files", args))
        assertTrue(data.getBoolean("truncated"))
        val files = data.getJSONArray("files")
        assertEquals(big, files.getJSONObject(0).getString("text"))
        assertEquals("RESPONSE_LIMIT", files.getJSONObject(1).getJSONObject("error").getString("code"))
        assertEquals("return 3", files.getJSONObject(2).getString("text"))
        val oversized = JSONArray(List(9) { JSONObject().put("path", "c.lua") })
        assertTrue(fixture.backend.call("read_files", args.put("files", oversized)).getBoolean("isError"))
    }

    @Test fun staticChecksAreReadOnlyVersionedAndRestrictedToTheAuthorizedSource() {
        val fixture = readFixture()
        Files.writeString(fixture.scope.resolve("view.lua"), "error('not executed')\nreturn { TextView, layout_weight=1 }\n")
        Files.writeString(fixture.scope.resolve("bad.lua"), "local value =")
        Files.writeString(fixture.scope.resolve("large.lua"), "-".repeat(MAX_MCP_CHECK_BYTES + 1))
        Files.write(fixture.scope.resolve("binary.lua"), byteArrayOf(0xff.toByte()))
        val args = fixture.args().put("path", "view.lua")
        val version = successful(fixture.backend.call("read_file", args)).getString("version")
        val syntax = successful(fixture.backend.call("check_lua_syntax", args))
        assertEquals(version, syntax.getString("version"))
        assertEquals(0, syntax.getJSONArray("diagnostics").length())
        val unknownParent = successful(fixture.backend.call("layout_check", args))
        assertFalse(unknownParent.getBoolean("complete"))
        val layout = successful(fixture.backend.call("layout_check", args.put("parent", "LinearLayout")))
        assertTrue(layout.getBoolean("complete"))
        assertEquals(version, layout.getString("version"))

        val invalid = fixture.backend.call("check_lua_syntax", fixture.args().put("path", "bad.lua"))
        assertTrue(invalid.getBoolean("isError"))
        assertEquals("SYNTAX_ERROR", invalid.getJSONObject("structuredContent").getJSONArray("diagnostics")
            .getJSONObject(0).getString("code"))
        for ((path, code) in listOf("large.lua" to "SOURCE_LIMIT", "binary.lua" to "NOT_UTF8", "../other.lua" to "REQUEST_REJECTED")) {
            val error = fixture.backend.call("layout_check", fixture.args().put("path", path))
            assertTrue(error.getBoolean("isError"))
            assertEquals(code, error.getJSONObject("structuredContent").getJSONObject("error").getString("code"))
        }
    }

    private data class ReadFixture(val scope: McpProjectRegistry, val backend: McpProjectBackend) {
        fun args() = JSONObject().put("projectHandle", scope.handle)
    }

    private fun readFixture(): ReadFixture {
        val base = temporary.root.toPath().toRealPath()
        val scope = McpProjectRegistry(Files.createDirectory(base.resolve("project")).toString(), false)
        val backend = McpProjectBackend(scope, base.resolve("history").toString(), { _, _, _ -> error("Read-only fixture") }, { "docs" })
        return ReadFixture(scope, backend)
    }

    private fun successful(reply: JSONObject): JSONObject {
        assertFalse(reply.toString(), reply.getBoolean("isError"))
        return reply.getJSONObject("structuredContent")
    }
}
