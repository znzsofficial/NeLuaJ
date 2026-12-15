package com.nekolaska.editor

import com.nekolaska.language.RunSnapshot
import java.io.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NeLuaRunTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun selectingEmbeddedRunnerNeverRedirectsPackagingOrFallsBack() {
        assertEquals("ide", NeLuaRun.target("ide", pack = false, internalRunner = true))
        assertEquals("com.nekolaska.nelua.runner", NeLuaRun.target("ide", pack = false, internalRunner = false))
        for (local in listOf(false, true))
            assertEquals("com.nekolaska.Builder", NeLuaRun.target("ide", pack = true, internalRunner = local))
    }

    @Test fun snapshotUsesUnsavedApplicationLoweringAndKnownPathsOnly() {
        val root = temp.newFolder("project")
        val file = root.resolve("main.lua").apply { writeText("return invalid") }
        root.resolve("data.lua").writeText("return {}")
        val source = "--!nelua\nlocal d: table? = require('data')\nreturn function() return d?.x ?? 10 end"
        val plan = NeLuaRun.prepare(temp.root.path, root.path, file.path, source)
        assertNull(plan.error)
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
