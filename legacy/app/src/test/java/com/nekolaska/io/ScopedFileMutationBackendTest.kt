package com.nekolaska.io

import com.nekolaska.mcp.server.McpProjectRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID

class ScopedFileMutationBackendTest {
    @get:Rule val temporary = TemporaryFolder()
    private val engine = FileMutationEngine
    private lateinit var token: String
    private lateinit var base: Path
    private lateinit var project: Path
    private lateinit var storage: String
    private val scopeId: String get() = project.toString()
    private class InterruptedPublication : Error()

    @Before fun setUp() {
        base = temporary.root.toPath().toRealPath()
        project = Files.createDirectory(base.resolve("project"))
        storage = base.resolve("history").toString()
        token = engine.tryAcquire("scoped test")
        assertNotEquals("", token)
    }

    @After fun tearDown() {
        MutationTestHook.checkpoint = null
        engine.release(token)
    }

    private fun request(path: Path, kind: String = "write", target: Path? = null, tx: String = UUID.randomUUID().toString()): JSONObject {
        val op = JSONObject().put("kind", kind).put("path", path.toString())
        if (kind == "write") op.put("content", "updated")
        if (target != null) op.put("target", target.toString())
        val expected = JSONArray(listOfNotNull(path, target).map {
            JSONObject().put("path", it.toString()).put("version", JSONObject(engine.observe(it.toString())).getString("version"))
        })
        return JSONObject().put("transactionId", tx).put("scopeId", scopeId).put("operation", op).put("expected", expected)
    }

    private fun local(request: JSONObject) = JSONObject(engine.execute(token, storage, request.toString()))
    private fun version(path: Path) = JSONObject(engine.observe(path.toString())).getString("version")
    private fun reserve(backend: ScopedFileMutationBackend, requestId: String) =
        JSONObject(backend.beginExternal(token, storage, scopeId, requestId, "{}")).getString("transactionId")
    private fun resultId(result: JSONObject) = result.getString("transactionId")
    private fun error(result: JSONObject) = result.getJSONObject("error").getString("code")

    @Test fun requestLookupReportsTheJournalWithoutAttributingLaterExternalEdits() {
        val scoped = McpProjectRegistry(scopeId, true).fileBackend(storage)
        val requestId = "interrupted write"
        val tx = reserve(scoped, requestId)
        val path = project.resolve("main.lua")
        val operation = request(path, tx = tx).toString()
        MutationTestHook.checkpoint = { if (it == "prepared") throw InterruptedPublication() }
        assertThrows(InterruptedPublication::class.java) { scoped.execute(token, storage, operation) }
        MutationTestHook.checkpoint = null
        Files.writeString(path, "outside edit")

        val recorded = checkNotNull(scoped.getResultByRequestId(requestId))
        assertEquals(tx, recorded.getString("transactionId"))
        assertEquals("result_pending", recorded.getString("status"))
        assertEquals("PREPARED", recorded.getString("commitState"))
        assertFalse(recorded.has("changes"))
        assertEquals("outside edit", Files.readString(path))
    }

    @Test fun sharedHistoryKeepsExactHeadAndRefusesPathsOutsideProject() {
        val scoped = McpProjectRegistry(scopeId, true).fileBackend(storage)
        val inside = resultId(local(request(project.resolve("inside.lua"))))
        val adjacent = Files.createDirectory(base.resolve("project-sibling")).resolve("notes.lua")
        val outside = resultId(local(request(adjacent)))
        assertEquals("updated", Files.readString(adjacent))

        assertEquals(inside, JSONArray(scoped.listResults(storage, scopeId)).getJSONObject(0).getString("transactionId"))
        assertEquals(1, JSONArray(scoped.listResults(storage, scopeId)).length())
        assertEquals("SCOPE_MISMATCH", assertThrows(FileMutationFailure::class.java) { scoped.peek(storage, "undo") }.code)
        assertEquals("SCOPE_MISMATCH", assertThrows(FileMutationFailure::class.java) { scoped.getResult(storage, outside) }.code)
        assertEquals("SCOPE_MISMATCH", assertThrows(FileMutationFailure::class.java) { scoped.observe(adjacent.toString()) }.code)

        val stale = JSONObject(scoped.historyExternal(token, storage, scopeId, "undo", inside, reserve(scoped, "stale head")))
        assertEquals("HISTORY_CONFLICT", error(stale))
        val denied = JSONObject(scoped.historyExternal(token, storage, scopeId, "undo", outside, reserve(scoped, "actual head")))
        assertEquals("SCOPE_MISMATCH", error(denied))
        assertEquals("updated", Files.readString(adjacent))

        assertEquals("committed", JSONObject(engine.history(token, storage, scopeId, "undo", outside)).getString("outcome"))
        assertFalse(Files.exists(adjacent))
        assertEquals("SCOPE_MISMATCH", assertThrows(FileMutationFailure::class.java) { scoped.peek(storage, "redo") }.code)
        assertEquals(inside, JSONObject(scoped.peek(storage, "undo")).getString("id"))
    }

    @Test fun oldLocalPublicationCannotUndoTheAuthorizedDirectoryItself() {
        Files.delete(project)
        val inside = project.resolve("nested/main.lua")
        val transaction = local(request(inside))
        assertEquals("committed", transaction.getString("outcome"))
        val scoped = McpProjectRegistry(scopeId, true).fileBackend(storage)
        val id = resultId(transaction)

        assertEquals("SCOPE_MISMATCH", assertThrows(FileMutationFailure::class.java) { scoped.peek(storage, "undo") }.code)
        assertEquals("SCOPE_MISMATCH", assertThrows(FileMutationFailure::class.java) { scoped.getResult(storage, id) }.code)
        assertEquals("SCOPE_MISMATCH", error(JSONObject(scoped.historyExternal(token, storage, scopeId, "undo", id, reserve(scoped, "undo root")))))
        assertEquals("updated", Files.readString(inside))
    }

    @Test fun recoveryLeavesUnfinishedOutsideHistoryForTheLocalEngine() {
        val scoped = McpProjectRegistry(scopeId, true).fileBackend(storage)
        val sibling = Files.createDirectory(base.resolve("sibling"))
        val source = Files.writeString(sibling.resolve("source"), "original")
        val target = sibling.resolve("target")
        val rename = request(source, "rename", target)
        MutationTestHook.checkpoint = { if (it == "removed:0") throw InterruptedPublication() }
        assertThrows(InterruptedPublication::class.java) { local(rename) }
        MutationTestHook.checkpoint = null
        assertFalse(Files.exists(source))
        assertFalse(Files.exists(target))

        val rejected = JSONObject(scoped.recoverPending(token, storage, scopeId))
        assertFalse(rejected.getBoolean("recovered"))
        assertEquals("SCOPE_MISMATCH", error(rejected))
        assertFalse(Files.exists(source))
        assertFalse(Files.exists(target))
        assertTrue(JSONObject(engine.recover(token, storage, scopeId)).getBoolean("recovered"))
        assertEquals("original", Files.readString(source))
    }

    @Test fun admissionReadsEachHealthyJournalOnceAndRetryOnlyReadsItsOwnResultAgain() {
        val scoped = McpProjectRegistry(scopeId, true).fileBackend(storage)
        val terminalCount = 13
        repeat(terminalCount) { n ->
            assertEquals("committed", local(request(project.resolve("old-$n"))).getString("outcome"))
        }
        engine.release(token)
        token = scoped.tryAcquire("new inbound")
        assertNotEquals("", token)
        var reads = 0
        MutationTestHook.checkpoint = { if (it == "journal:read") reads++ }

        val report = JSONObject(scoped.recoverPending(token, storage, scopeId))
        assertTrue(report.toString(), report.getBoolean("recovered"))
        assertEquals(0, report.getJSONArray("results").length())
        assertEquals(terminalCount, reads)

        val tx = reserve(scoped, "measured write")
        val file = project.resolve("new")
        val created = JSONObject(scoped.execute(token, storage, request(file, tx = tx).toString()))
        assertEquals("committed", created.getString("outcome"))
        assertEquals(tx, resultId(JSONObject(scoped.finishExternal(token, storage, "measured write", created.toString()))))
        // Admission and the execute guard each read the existing ledger; compaction sees the new
        // journal too, and finishExternal reads the one durable answer.
        assertEquals(3 * terminalCount + 2, reads)

        engine.release(token)
        token = scoped.tryAcquire("inbound retry")
        reads = 0
        assertTrue(JSONObject(scoped.recoverPending(token, storage, scopeId)).getBoolean("recovered"))
        val retry = JSONObject(scoped.beginExternal(token, storage, scopeId, "measured write", "{}"))
        assertEquals(tx, resultId(retry.getJSONObject("result")))
        assertEquals(terminalCount + 2, reads)

        reads = 0
        val listed = JSONArray(scoped.listResults(storage, scopeId))
        assertEquals(terminalCount + 1, listed.length())
        assertEquals(terminalCount + 1, reads)
        assertEquals(tx, resultId(listed.getJSONObject(listed.length() - 1)))
    }

    @Test fun freshScopedAdmissionFindsAndSettlesAnInterruptedLocalWrite() {
        val scoped = McpProjectRegistry(scopeId, true).fileBackend(storage)
        assertTrue(JSONObject(scoped.recoverPending(token, storage, scopeId)).getBoolean("recovered"))
        for ((point, expected) in listOf("prepared" to "rolled_back", "committed" to "committed")) {
            engine.release(token)
            token = engine.tryAcquire("local writer")
            val file = project.resolve(point)
            val localRequest = request(file)
            MutationTestHook.checkpoint = { if (it == point) throw InterruptedPublication() }
            assertThrows(InterruptedPublication::class.java) { local(localRequest) }
            MutationTestHook.checkpoint = null
            assertEquals("", scoped.tryAcquire("other inbound"))
            engine.release(token)
            token = scoped.tryAcquire("after interruption")
            assertNotEquals("", token)

            val denied = JSONObject(scoped.execute(token, storage, request(project.resolve("denied-$point")).toString()))
            assertEquals("RECOVERY_REQUIRED", error(denied))
            val report = JSONObject(scoped.recoverPending(token, storage, scopeId))
            assertTrue(report.toString(), report.getBoolean("recovered"))
            val recovered = report.getJSONArray("results").getJSONObject(0)
            assertEquals(resultId(localRequest), resultId(recovered))
            assertEquals(expected, recovered.getString("outcome"))
            if (expected == "committed") assertEquals("updated", Files.readString(file)) else assertFalse(Files.exists(file))
        }
    }

    @Test fun scopedRetryFinishesThePublishedRequestWithoutReapplyingHistory() {
        val scoped = McpProjectRegistry(scopeId, true).fileBackend(storage)
        val requestId = "lost response"
        val tx = reserve(scoped, requestId)
        val file = project.resolve("published")
        MutationTestHook.checkpoint = { if (it == "history") throw InterruptedPublication() }
        assertThrows(InterruptedPublication::class.java) {
            scoped.execute(token, storage, request(file, tx = tx).toString())
        }
        MutationTestHook.checkpoint = null
        engine.release(token)
        token = scoped.tryAcquire("retry after connection loss")
        val report = JSONObject(scoped.recoverPending(token, storage, scopeId))
        assertTrue(report.toString(), report.getBoolean("recovered"))
        assertEquals(tx, resultId(report.getJSONArray("results").getJSONObject(0)))
        val retried = JSONObject(scoped.beginExternal(token, storage, scopeId, requestId, "{}")).getJSONObject("result")
        assertEquals(tx, resultId(retried))
        assertEquals("committed", retried.getString("outcome"))
        assertEquals("updated", Files.readString(file))
        val undo = scoped.historyExternal(token, storage, scopeId, "undo", tx, reserve(scoped, "undo once"))
        assertEquals("committed", JSONObject(undo).getString("outcome"))
        assertEquals("null", scoped.peek(storage, "undo"))
        assertFalse(Files.exists(file))
    }

    @Test fun scopedAdmissionRechecksDirectoryIdentityAfterASuccessfulScan() {
        val scoped = McpProjectRegistry(scopeId, true).fileBackend(storage)
        assertEquals("committed", local(request(project.resolve("original"))).getString("outcome"))
        val replacement = createReplacementDirectory(project)
        Files.writeString(replacement.resolve("replacement"), "untouched")
        MutationTestHook.checkpoint = {
            if (it == "journal:read") {
                Files.move(project, base.resolve("moved"))
                Files.move(replacement, project)
            }
        }
        val denied = JSONObject(scoped.recoverPending(token, storage, scopeId))
        assertFalse(denied.getBoolean("recovered"))
        assertEquals("SCOPE_REVOKED", error(denied))
        assertEquals("untouched", Files.readString(project.resolve("replacement")))
    }

    @Test fun scopedWriteAndHistoryRetainImplicitProjectParents() {
        val scoped = McpProjectRegistry(scopeId, true).fileBackend(storage)
        val inside = project.resolve("nested/main.lua")
        val id = reserve(scoped, "create")
        val created = JSONObject(scoped.execute(token, storage, request(inside, tx = id).toString()))
        assertEquals(created.toString(), "committed", created.getString("outcome"))
        assertEquals(id, JSONObject(scoped.peek(storage, "undo")).getString("id"))

        val undo = JSONObject(scoped.historyExternal(token, storage, scopeId, "undo", id, reserve(scoped, "undo")))
        assertEquals(undo.toString(), "committed", undo.getString("outcome"))
        assertFalse(Files.exists(inside.parent))

        val redo = JSONObject(scoped.historyExternal(token, storage, scopeId, "redo", id, reserve(scoped, "redo")))
        assertEquals(redo.toString(), "committed", redo.getString("outcome"))
        assertEquals("updated", Files.readString(inside))
        assertTrue(JSONObject(scoped.recover(token, storage, scopeId)).getBoolean("recovered"))
    }

    @Test fun checksProjectIdentityAtTheFirstFileMove() {
        val registry = McpProjectRegistry(scopeId, true)
        val scoped = registry.fileBackend(storage)
        val file = Files.writeString(project.resolve("main.lua"), "original")
        val replacement = createReplacementDirectory(project)
        Files.writeString(replacement.resolve(file.fileName), "original")
        val tx = reserve(scoped, "staged change")
        MutationTestHook.checkpoint = {
            if (it == "staged:0") {
                Files.move(project, base.resolve("moved"))
                Files.move(replacement, project)
            }
        }
        val denied = JSONObject(scoped.execute(token, storage, request(file, tx = tx).toString()))
        assertEquals(denied.toString(), "SCOPE_REVOKED", error(denied))
        assertFalse(registry.isActive())
        assertEquals("original", Files.readString(file))
        assertEquals("original", Files.readString(base.resolve("moved/main.lua")))
    }

    @Test fun revocationDuringPublicationPreservesCommittedFact() {
        val registry = McpProjectRegistry(scopeId, true)
        val scoped = registry.fileBackend(storage)
        val source = Files.writeString(project.resolve("source"), "original")
        val target = project.resolve("target")
        val tx = reserve(scoped, "rename")
        MutationTestHook.checkpoint = { if (it == "published:0") registry.revoke() }
        val result = JSONObject(scoped.execute(token, storage, request(source, "rename", target, tx).toString()))
        assertEquals(result.toString(), "committed", result.getString("outcome"))
        assertEquals("original", Files.readString(target))
        assertFalse(registry.isActive())

        val settled = JSONObject(scoped.finishExternal(token, storage, "rename", result.toString()))
        assertEquals("committed", settled.getString("outcome"))
        assertEquals(tx, resultId(settled))
        assertEquals("committed", JSONObject(engine.getResult(storage, tx)).getString("outcome"))
    }

    @Test fun editorSaveWithAnInboundTokenUsesTheSameScope() {
        val registry = McpProjectRegistry(scopeId, true)
        val scoped = registry.fileBackend(storage)
        engine.release(token)
        token = scoped.tryAcquire("prepare editor")
        assertNotEquals("", token)

        val inside = Files.writeString(project.resolve("main.lua"), "original")
        val outside = Files.writeString(base.resolve("other.lua"), "original")
        val rejected = JSONObject(engine.saveText(token, outside.toString(), "editor changed", version(outside)))
        assertEquals("SCOPE_MISMATCH", error(rejected))
        assertEquals("original", Files.readString(outside))

        MutationTestHook.checkpoint = { if (it == "save-staged") registry.revoke() }
        val cancelled = JSONObject(engine.saveText(token, inside.toString(), "editor changed", version(inside)))
        assertEquals("SCOPE_REVOKED", error(cancelled))
        assertEquals("original", Files.readString(inside))
    }

    @Test fun backendCannotBeRedirectedToOtherStorageOrScope() {
        val scoped = McpProjectRegistry(scopeId, true).fileBackend(storage)
        val otherStorage = base.resolve("other-store")
        val wrongStorage = JSONObject(scoped.beginExternal(token, otherStorage.toString(), scopeId, "one", "{}"))
        assertEquals("SCOPE_MISMATCH", error(wrongStorage))
        assertFalse(Files.exists(otherStorage))
        assertEquals("SCOPE_MISMATCH", assertThrows(FileMutationFailure::class.java) { scoped.peek(otherStorage.toString(), "undo") }.code)

        val wrongScope = JSONObject(scoped.recover(token, storage, base.resolve("other-project").toString()))
        assertEquals("SCOPE_MISMATCH", error(wrongScope))
    }

    @Test fun canonicalDeleteRetriesMatchOnlyIdenticalLegacyArguments() {
        val scoped = McpProjectRegistry(scopeId, true).fileBackend(storage)
        for (name in listOf("delete_file", "delete_folder")) {
            val path = if (name == "delete_folder") Files.createDirectory(project.resolve(name))
                else Files.writeString(project.resolve(name), "original")
            val args = JSONObject().put("requestId", name).put("expectedVersion", version(path)).put("path", name)
            fun command(operation: String) = JSONObject().put("name", operation).put("args", args).toString()
            val tx = JSONObject(engine.beginExternal(token, storage, scopeId, name, command(name))).getString("transactionId")
            assertEquals("committed", local(request(path, "delete", tx = tx)).getString("outcome"))

            val retry = JSONObject(scoped.beginExternal(token, storage, scopeId, name, command("delete_path")))
            assertEquals(tx, resultId(retry.getJSONObject("result")))
            assertFalse(Files.exists(path))
            assertEquals("REQUEST_ID_REUSED", error(JSONObject(scoped.beginExternal(token, storage, scopeId, name, command("other")))))
            args.put("path", "another")
            assertEquals("REQUEST_ID_REUSED", error(JSONObject(scoped.beginExternal(token, storage, scopeId, name, command("delete_path")))))
        }
    }
}
