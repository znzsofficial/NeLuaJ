package com.nekolaska.home

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.WRITE
import java.util.concurrent.Callable
import java.util.concurrent.Executors

class HomeProjectHistoryTest {
    @get:Rule val temp = TemporaryFolder()
    private val file get() = temp.root.resolve("kv/home/recent-projects.json")
    private val history get() = HomeProjectHistory(file.path)

    @Test fun missingAndLegacyEmptyTableAreValidWithoutCreatingFilesOnRead() {
        assertNull(history.list().error)
        assertFalse(file.parentFile.exists())
        file.parentFile.mkdirs()
        file.writeText("""{"v":{}}""")
        assertTrue(history.list().records.isEmpty())
        assertNull(history.record("/Projects//书😀/", 42))
        val row = JSONObject(file.readText()).getJSONArray("v").getJSONObject(0)
        assertEquals("/Projects/书😀", row.getString("path"))
        assertEquals(42L, row.getLong("openedAt"))
        assertFalse(file.parentFile.listFiles()!!.any { it.name.endsWith(".tmp") })
    }

    @Test fun oldKvEnvelopeSortsStablyDeduplicatesAndMergesRenameByNewestTime() {
        file.parentFile.mkdirs()
        file.writeText("""{"v":[{"path":"/Projects/A","openedAt":10},
            {"path":"/Projects/B","openedAt":1.7e12},
            {"path":"/Projects/C","openedAt":"1700000000000"},
            {"path":"\\Projects\\B/","openedAt":99}]}""")
        val before = history.list()
        assertNull(before.error)
        assertEquals(listOf("/Projects/B", "/Projects/C", "/Projects/A"), before.records.map { it.path })
        assertNull(history.rename("/Projects/B/", "/Projects/A"))
        val after = history.list()
        assertEquals(2, after.count)
        assertEquals(HomeProjectHistory.Record("/Projects/A", 1700000000000), after.recordAt(0))
        val saved = file.readBytes()
        assertNull(history.rename("/Projects/B", "/Projects/A"))
        assertArrayEquals(saved, file.readBytes())
        assertNull(history.record("/Projects/C", 1700000000000))
        assertEquals("/Projects/C", history.list().recordAt(0).path)
    }

    @Test fun corruptedOrUnknownFormatsBlockWritesAndDoNotFallBackToStaleBackup() {
        file.parentFile.mkdirs()
        file.resolveSibling("${file.name}.bak").writeText("""{"v":[]}""")
        for (text in listOf("", "false", "{}", """{"v":[{}]}""", """{"v":{},"v":[]}""",
                """{"v":[{"path":123}]}""", """{"v":[{"path":"/a","openedAt":-1}]}""",
                """{"v":[{"path":"/a","openedAt":12.5}]}""", """{"v":[{"path":"/a/../b"}]}""",
                """{"v":[{"path":"/a","unknown":1}]}""", """{"v":[]} garbage""")) {
            file.writeText(text)
            assertEquals(text, "recent_corrupt", history.list().error)
            assertEquals("recent_corrupt", history.record("/Projects/Real", 100))
            assertEquals("recent_corrupt", history.rename("/Projects/X", "/Projects/Y"))
            assertEquals(text, file.readText())
        }
        file.writeBytes(byteArrayOf(0xc0.toByte(), 0x80.toByte()))
        assertEquals("recent_corrupt", history.record("/Projects/A"))
        file.writeBytes(ByteArray(256 * 1024 + 1))
        assertEquals("read_failed", history.list().error)
        assertNotNull(history.record("/Projects/A"))
        assertEquals(256 * 1024 + 1L, file.length())
    }

    @Test fun legacyBackupReadsArePassiveAndUpdatesIncludeItsRows() {
        file.parentFile.mkdirs()
        val bak = file.resolveSibling("${file.name}.bak")
        bak.writeText("""{"v":[{"path":"/Projects/A","openedAt":11}]}""")
        assertEquals("/Projects/A", history.list().recordAt(0).path)
        assertFalse(file.exists())
        assertNull(history.record("/Projects/B", 12))
        assertEquals(listOf("/Projects/B", "/Projects/A"), history.list().records.map { it.path })
        assertTrue(file.isFile)
    }

    @Test fun concurrentWritersDoNotLoseRowsAndLateUpdatesRespectTheLimit() {
        val pool = Executors.newFixedThreadPool(4)
        try {
            val work = (1L..32L).map { time -> Callable { history.record("/Projects/p$time", time) } }
            pool.invokeAll(work).forEach { assertNull(it.get()) }
        } finally {
            pool.shutdownNow()
        }
        assertNull(history.record("/Projects/p32", 1L))
        assertEquals((32L downTo 3L).toList(), history.list().records.map { it.openedAt })
        val lock = file.resolveSibling(".${file.name}.lock")
        FileChannel.open(lock.toPath(), CREATE, WRITE).use { channel ->
            requireNotNull(channel.tryLock()).use {
                assertEquals("recent_write_failed", history.rename("/Projects/p32", "/Projects/renamed"))
                assertEquals("/Projects/p32", history.list().recordAt(0).path)
            }
        }
        assertNull(history.rename("/Projects/p32", "/Projects/renamed"))
        assertEquals("/Projects/renamed", history.list().recordAt(0).path)
    }
}
