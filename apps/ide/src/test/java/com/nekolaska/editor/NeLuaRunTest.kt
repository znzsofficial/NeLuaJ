package com.nekolaska.editor

import com.nekolaska.language.RunSnapshot
import com.nekolaska.language.RunDiagnostic
import java.io.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NeLuaRunTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun eachProviderCanGrantOnlyItsOwnSnapshotSubtree() {
        val old = "github.znzsofficial.neluaj.fileprovider"
        val native = RunSnapshot.NATIVE_IDE + ".fileprovider"
        assertTrue(RunSnapshot.accepts(old, "/cache/nelua-runs/run-1.nlr"))
        assertTrue(RunSnapshot.accepts(native, "/runs/run-1.nlr"))
        assertFalse(RunSnapshot.accepts(native, "/cache/nelua-runs/run-1.nlr"))
        for (path in listOf(null, "/runs/run-1.nlr", "/cache/nelua-runs/../run-1.nlr", "/cache/run-2.nlr"))
            assertFalse(RunSnapshot.accepts(old, path))
        assertFalse(RunSnapshot.accepts("other.fileprovider", "/runs/run-1.nlr"))
        assertFalse(RunSnapshot.accepts(native, "/runs/run-a/b.nlr"))
        RunSnapshot.checkInput(RunSnapshot.DIRECT_CONTRACT, native, "/runs/run-1.nlr")
        RunSnapshot.checkInput(RunSnapshot.CONTRACT, old, "/cache/nelua-runs/run-1.nlr")
        assertThrows(IOException::class.java) {
            RunSnapshot.checkInput(RunSnapshot.CONTRACT, native, "/runs/run-1.nlr")
        }
        assertThrows(IOException::class.java) {
            RunSnapshot.checkInput(RunSnapshot.DIRECT_CONTRACT, old, "/cache/nelua-runs/run-1.nlr")
        }
    }

    @Test fun rejectedSourceKeepsOriginalBufferOffsetAndModuleVersion() {
        val main = temp.newFile("main.lua").apply { writeText("return 1") }
        val source = "-- 😀\r\nreturn missing"
        fun prepare(text: String) = NeLuaRun.prepare(temp.root.path, temp.root.path, main.path, text)
        val local = prepare(source)
        assertNull(local.file)
        val hit = requireNotNull(local.sourceLocation)
        assertEquals(source.indexOf("missing"), hit.offset)
        assertNull(hit.version)
        val other = temp.newFile("other.lua").apply { writeText(source) }
        val remote = requireNotNull(prepare("return require('other')").sourceLocation)
        assertEquals(other.path, remote.path)
        assertNotNull(remote.version)
        assertEquals(hit.offset, remote.offset)
    }

    @Test fun missingOrIncompatibleRuntimeCannotConsumeSnapshots() {
        assertThrows(IOException::class.java) { RunSnapshot.checkContract(null) }
        for (value in listOf(null, "nelua-0", "nelua-1x", "x".repeat(65), RunSnapshot.CONTRACT + "\r\n")) {
            val apk = temp.newFile()
            java.util.zip.ZipOutputStream(apk.outputStream()).use { out ->
                if (value != null) {
                    out.putNextEntry(java.util.zip.ZipEntry(RunSnapshot.MARKER))
                    out.write(value.toByteArray())
                }
            }
            java.util.zip.ZipFile(apk).use {
                if (value == RunSnapshot.CONTRACT + "\r\n") RunSnapshot.checkRuntime(it)
                else assertThrows(IOException::class.java) { RunSnapshot.checkRuntime(it) }
            }
        }
    }

    @Test fun storageScopeFollowsProjectDirectoryNotPackageOrBuffer() {
        fun scope(folder: File, source: String): String {
            val file = folder.resolve("main.lua").apply { writeText("return function() end") }
            folder.resolve("nelua.json").writeText("""{"appName":"same","packageName":"org.demo"}""")
            val plan = NeLuaRun.prepare(temp.root.path, folder.path, file.path, source)
            try {
                assertNull(plan.error)
                return requireNotNull(plan.storageScope)
            } finally { plan.discard() }
        }
        val a = temp.newFolder("first")
        val b = temp.newFolder("copy")
        val first = scope(a, "return function() end")
        assertEquals(first, scope(a, "return function() return 1 end"))
        assertNotEquals(first, scope(b, "return function() end"))
    }

    @Test fun missingPageCanBeLocatedOnlyInTheVerifiedConfigAndRetried() {
        val root = temp.newFolder("project")
        val file = root.resolve("main.lua").apply { writeText("return function() end") }
        val config = root.resolve("nelua.json")
        config.writeText("""{"appName":"demo","packageName":"org.test",
            "pages":{
            "detail":"missing"}}""")
        fun prepare() = NeLuaRun.prepare(temp.root.path, root.path, file.path, file.readText())
        val failed = prepare()
        assertNull(failed.file)
        val hit = failed.configLocation!!
        assertEquals(config.path, hit.path)
        assertEquals(3, hit.line)
        assertNotNull(hit.version)
        assertNull(failed.locate("nelua.json:3: fake"))
        val stale = NeLuaProject.snapshot(root, file, file.readText()) {
            config.writeText(config.readText().replace("missing", "main"))
        }
        assertNull(stale.configIssue)
        assertTrue(stale.sources.isEmpty())
        val retry = prepare()
        assertNull(retry.error)
        assertNull(retry.configLocation)
        retry.discard()
    }

    @Test fun selectingEmbeddedRunnerNeverRedirectsPackagingOrFallsBack() {
        val legacy = "github.znzsofficial.neluaj"
        val native = RunSnapshot.NATIVE_IDE
        assertEquals(native, NeLuaRun.target(native, pack = false, internalRunner = true))
        assertEquals(legacy, NeLuaRun.target(legacy, pack = false, internalRunner = true))
        assertEquals("com.nekolaska.nelua.runner", NeLuaRun.target(legacy, pack = false, internalRunner = false))
        for (local in listOf(false, true)) {
            assertEquals("com.nekolaska.Builder", NeLuaRun.target(legacy, pack = true, internalRunner = local))
            assertEquals(native, NeLuaRun.target(native, pack = true, internalRunner = local))
            assertEquals(native, NeLuaRun.target(native, pack = false, internalRunner = local))
        }
    }

    @Test fun snapshotUsesUnsavedApplicationLoweringAndKnownPathsOnly() {
        val root = temp.newFolder("project")
        val file = root.resolve("main.lua").apply { writeText("return invalid") }
        root.resolve("data.lua").writeText("return {}")
        val source = "--!nelua\nlocal d: table? = require('data')\nreturn function() return d?.x ?? 10 end"
        val plan = NeLuaRun.prepare(temp.root.path, root.path, file.path, source)
        assertNull(plan.error)
        assertEquals(RunSnapshot.CONTRACT, plan.contract)
        val files = plan.file!!.inputStream().use(RunSnapshot::read)
        val actual = files.getValue("main.lua").decodeToString()
        assertTrue(actual.contains("return function"))
        assertFalse("??" in actual || ": table" in actual)
        assertEquals("return invalid", file.readText())
        assertEquals(file.path, plan.locate("main.lua:3: fail")!!.path)
        assertNotNull(plan.locate("@data.lua:1: fail")!!.version)
        assertNull(plan.locate("foreign.lua:1: fake"))
        assertNull(plan.locate("../data.lua:1: fake"))
        assertNull(plan.locate("wrapped data.lua:1: nested"))
        assertNull(plan.locate("main.lua:0: invalid"))
        plan.discard()
        assertFalse(plan.file.exists())
    }

    @Test fun directSnapshotKeepsOriginalBufferModulesAndAssetsWithTheirOwnProtocol() {
        val root = temp.newFolder("direct")
        val file = root.resolve("main.lua").apply { writeText("return invalid") }
        val module = "local n = 1\r\nn += 2\r\nreturn { x = n }"
        root.resolve("data.lua").writeText(module)
        val asset = root.resolve("assets").apply { mkdir() }.resolve("a.txt").apply { writeText("内容") }
        val source = "--!nelua\r\n-- 😀\r\nlocal d: table? = require('data')\r\nreturn function() return d?.x ?? 10 end"
        val plan = NeLuaRun.prepareDirect(temp.root.path, root.path, file.path, source)
        try {
            assertNull(plan.error)
            assertEquals(RunSnapshot.DIRECT_CONTRACT, plan.contract)
            val files = requireNotNull(plan.file).inputStream().use(RunSnapshot::read)
            assertArrayEquals(source.toByteArray(), files["main.lua"])
            assertArrayEquals(module.toByteArray(), files["data.lua"])
            assertArrayEquals(asset.readBytes(), files["assets/a.txt"])
            assertEquals("return invalid", file.readText())
            assertNull(requireNotNull(plan.locate("main.lua:4: failed")).version)
            assertNotNull(requireNotNull(plan.locate("@data.lua:2: failed")).version)
        } finally { plan.discard() }
        val broken = "--!nelua\r\n-- 😀\r\nreturn missing"
        val rejected = NeLuaRun.prepareDirect(temp.root.path, root.path, file.path, broken)
        assertNull(rejected.file)
        assertEquals(broken.indexOf("missing"), rejected.sourceLocation?.offset)
    }

    @Test fun directRunAndBuilderShareDraftsWithoutWritingProjectFiles() {
        val root = temp.newFolder("overlays")
        val main = root.resolve("main.lua").apply { writeText("return 0") }
        val lib = root.resolve("lib.lua").apply { writeText("return 1") }
        val config = root.resolve("nelua.json").apply { writeText("{}") }
        val asset = root.resolve("assets").apply { mkdir() }.resolve("data.txt").apply { writeText("old") }
        val drafts = linkedMapOf(main to "return require('lib')", lib to "-- 😀\r\nreturn 2",
            config to """{"appName":"Draft","packageName":"org.example.draft"}""", asset to "新")
        for (pack in listOf(false, true)) {
            val plan = NeLuaRun.prepareDirect(temp.root.path, root.path, main.path, drafts.getValue(main), pack, drafts)
            try {
                assertNull(plan.error)
                val bytes = requireNotNull(plan.file).inputStream().use(RunSnapshot::read)
                for ((file, text) in drafts)
                    assertArrayEquals(text.toByteArray(), bytes[file.relativeTo(root).invariantSeparatorsPath])
                val hit = requireNotNull(plan.locate("lib.lua:2: failed"))
                assertNull(hit.version)
                assertEquals(NeLuaRun.fingerprint(drafts.getValue(lib)), hit.draft)
                assertNull(plan.locate("lib.lua:3: beyond"))
            } finally { plan.discard() }
        }
        val bad = drafts + (config to "{")
        val rejected = NeLuaRun.prepareDirect(temp.root.path, root.path, main.path, bad.getValue(main), true, bad)
        assertNull(rejected.file)
        assertEquals(NeLuaRun.fingerprint("{"), rejected.configLocation?.draft)
        assertEquals(listOf("return 0", "return 1", "{}", "old"), drafts.keys.map { it.readText() })
    }

    @Test fun replyUsesOnlyTheOriginalModuleLineRangeAndEditorRevision() {
        val root = temp.newFolder("diagnostics")
        val file = root.resolve("main.lua").apply { writeText("return 1") }
        val other = root.resolve("lib.lua").apply { writeText("-- comment\nreturn {}") }
        val plan = NeLuaRun.prepareDirect(temp.root.path, root.path, file.path, "-- 😀\r\nreturn require('lib')")
        try {
            assertNull(plan.error)
            val local = RunDiagnostic.at("error", "main.lua", 2)
            assertEquals(file.path, plan.locateDiagnostic(local, 4, 4)?.path)
            assertNull(plan.locateDiagnostic(local, 4, 5))
            assertNull(plan.locate("main.lua:3: beyond CRLF buffer"))
            assertNull(plan.locateDiagnostic(RunDiagnostic.at("error", "missing.lua", 1), 4, 4))
            assertNull(plan.locateDiagnostic(RunDiagnostic.at("error", "lib.lua", 3), 4, 4))
            val remote = RunDiagnostic.at("main.lua:1: not the target", "lib.lua", 2)
            val hit = requireNotNull(plan.locateDiagnostic(remote, 4, 4))
            assertEquals(other.path, hit.path)
            assertEquals(2, hit.line)
            assertNotNull(hit.version)
            other.writeText("return 42")
            assertNotEquals(hit.version, LuaDefinitions.read(other)?.version)
            assertEquals(hit, plan.locateDiagnostic(remote, 4, 4))
        } finally { plan.discard() }
    }

    @Test fun directSourceCannotBeSentToLoweredOnlyCompanions() {
        val old = RunSnapshot.CONTRACT
        val direct = RunSnapshot.DIRECT_CONTRACT
        assertTrue(NeLuaRun.compatible(old, old, false))
        assertTrue(NeLuaRun.compatible(old, direct, true))
        assertTrue(NeLuaRun.compatible(direct, direct, true))
        assertFalse(NeLuaRun.compatible(direct, old, true))
        assertFalse(NeLuaRun.compatible(direct, direct, false))
        assertFalse(NeLuaRun.compatible(direct, null, true))
        assertFalse(NeLuaRun.compatible(old, "nelua-3", true))
    }

    @Test fun resourceChangesInvalidateTheWholeSnapshot() {
        val root = temp.newFolder("withAssets")
        val file = root.resolve("main.lua").apply { writeText("return function() end") }
        val asset = root.resolve("assets").apply { mkdir() }.resolve("icon.png")
        asset.writeBytes(byteArrayOf(0, -1))
        val plan = NeLuaRun.prepare(temp.root.path, root.path, file.path, file.readText())
        assertNull(plan.error)
        val files = plan.file!!.inputStream().use(RunSnapshot::read)
        assertArrayEquals(asset.readBytes(), files["assets/icon.png"])
        plan.discard()
        val report = NeLuaProject.inspect(root, file, file.readText()) { asset.writeText("changed") }
        assertTrue(report, report.contains("已改变"))
    }

    @Test fun rejectsBinaryTruncationTrailingDataAndPathTraversal() {
        fun encode(path: String, text: String) = ByteArrayOutputStream().apply {
            RunSnapshot.write(this, mapOf(path to text))
        }.toByteArray()
        val bytes = encode("main.lua", "return {}")
        for (bad in listOf(bytes.dropLast(1).toByteArray(), bytes + 1.toByte(), encode("main.lua", "\u001bLua")))
            assertThrows(IOException::class.java) { RunSnapshot.read(bad.inputStream()) }
        assertThrows(IOException::class.java) { encode("../main.lua", "") }
    }
}
