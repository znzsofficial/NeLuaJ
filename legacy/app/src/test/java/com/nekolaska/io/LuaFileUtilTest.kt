package com.nekolaska.io

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNoException
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Paths
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.io.path.readText

class LuaFileUtilTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun childRejectsSeparatorsAndDotDot() {
        val root = Files.createTempDirectory("lua-file-child").toString()
        assertEquals(
            Paths.get(root).resolve("ok").toAbsolutePath().normalize(),
            Paths.get(LuaFileUtil.child(root, "ok")!!).toAbsolutePath().normalize()
        )
        assertNull(LuaFileUtil.child(root, "../out"))
        assertNull(LuaFileUtil.child(root, "a/b"))
        assertNull(LuaFileUtil.child(root, ".."))
        assertNull(LuaFileUtil.child(root, ""))
    }

    @Test
    fun mkdirAndCreateStayInsideTheParent() {
        val root = Files.createTempDirectory("lua-file-mkdir")
        assertEquals("ok", LuaFileUtil.mkdirChild(root.toString(), "dir"))
        assertTrue(Files.isDirectory(root.resolve("dir")))
        assertEquals("bad_name", LuaFileUtil.mkdirChild(root.toString(), "../out"))
        assertFalse(Files.exists(root.parent.resolve("out")))

        assertEquals("ok", LuaFileUtil.createChild(root.toString(), "note.txt", "hi"))
        assertEquals("hi", root.resolve("note.txt").readText())
        assertEquals("exists", LuaFileUtil.createChild(root.toString(), "note.txt", "x"))
        assertEquals("bad_name", LuaFileUtil.createChild(root.toString(), "a/b.txt", "x"))
        assertFalse(Files.exists(root.resolve("a")))
    }

    @Test
    fun renameWithinDoesNotCreateParents() {
        val root = Files.createTempDirectory("lua-file-rename")
        val source = root.resolve("old.txt")
        Files.writeString(source, "body")

        assertEquals("ok", LuaFileUtil.renameWithin(source.toString(), "new.txt"))
        assertEquals("body", root.resolve("new.txt").readText())
        assertFalse(Files.exists(source))

        assertEquals("bad_name", LuaFileUtil.renameWithin(root.resolve("new.txt").toString(), "../escape"))
        assertTrue(Files.exists(root.resolve("new.txt")))
        assertFalse(Files.exists(root.parent.resolve("escape")))
    }

    @Test
    fun manualPasteOnlyCreatesNewChildrenOfAnExistingDirectory() {
        val root = temporary.newFolder().toPath()
        val source = Files.createDirectory(root.resolve("source"))
        val target = Files.createDirectory(root.resolve("target"))
        Files.writeString(source.resolve("main.lua"), "new")
        val occupied = Files.createDirectory(target.resolve("source"))
        Files.writeString(occupied.resolve("main.lua"), "original")

        assertEquals("exists", LuaFileUtil.copyNewChild(source.toString(), target.toString(), "source"))
        assertEquals("original", occupied.resolve("main.lua").readText())
        assertEquals("failed", LuaFileUtil.copyNewChild(source.toString(), source.toString(), "nested"))
        assertEquals("failed", LuaFileUtil.copyNewChild(source.toString(), target.toString(), "../escape"))
        val missing = root.resolve("missing")
        assertEquals("failed", LuaFileUtil.copyNewChild(source.toString(), missing.toString(), "source"))
        assertFalse(Files.exists(missing))
        assertFalse(Files.exists(root.resolve("escape")))
        assertFalse(Files.exists(source.resolve("nested")))
    }

    @Test
    fun competingManualPastesNeverReplaceTheWinner() {
        val root = temporary.newFolder().toPath()
        val target = Files.createDirectory(root.resolve("target"))
        val inputs = listOf("first", "second").map { Files.writeString(root.resolve(it), it) }
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(inputs.size)
        try {
            val attempts = inputs.map { source ->
                pool.submit<String> {
                    start.await()
                    LuaFileUtil.copyNewChild(source.toString(), target.toString(), "same")
                }
            }
            start.countDown()
            val statuses = attempts.map { it.get(10, TimeUnit.SECONDS) }
            assertEquals(setOf("ok", "exists"), statuses.toSet())
            assertEquals(inputs[statuses.indexOf("ok")].readText(), target.resolve("same").readText())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun manualCutResumesAfterPartialRemovalOnlyWhileTheCopyCoversTheSource() {
        val root = temporary.newFolder().toPath()
        val source = Files.createDirectory(root.resolve("source"))
        val target = Files.createDirectory(root.resolve("target"))
        val main = Files.writeString(source.resolve("main.lua"), "original")
        val child = Files.createDirectory(source.resolve("sub"))
        val binary = ByteArray(2 * 1024 * 1024) { it.toByte() }
        Files.write(child.resolve("large.bin"), binary)
        val removedChild = Files.writeString(child.resolve("already-removed"), "only left in the copy")

        assertEquals("ok", LuaFileUtil.copyNewChild(source.toString(), target.toString(), "source"))
        val installed = target.resolve("source")
        Files.delete(removedChild)
        Files.writeString(main, "new text") // same size, so existence/size alone is not enough
        assertFalse(LuaFileUtil.removeCopiedTree(source.toString(), target.toString(), "source"))
        assertEquals("new text", main.readText())
        assertTrue(Files.isRegularFile(child.resolve("large.bin")))
        assertEquals("only left in the copy", installed.resolve("sub/already-removed").readText())

        Files.writeString(main, "original")
        assertTrue(LuaFileUtil.removeCopiedTree(source.toString(), target.toString(), "source"))
        assertFalse(Files.exists(source))
        assertEquals("original", installed.resolve("main.lua").readText())
        assertTrue(binary.contentEquals(Files.readAllBytes(installed.resolve("sub/large.bin"))))
    }

    @Test
    fun manualCutDoesNotFollowOrOverwriteSymbolicLinkEntries() {
        val root = temporary.newFolder().toPath()
        val target = Files.createDirectory(root.resolve("target"))
        val referent = Files.writeString(root.resolve("original"), "keep")
        val source = runCatching { Files.createSymbolicLink(root.resolve("alias"), referent) }.getOrElse {
            assumeNoException(it)
            return
        }
        val occupied = Files.createSymbolicLink(target.resolve("occupied"), root.resolve("missing"))
        assertEquals("exists", LuaFileUtil.copyNewChild(source.toString(), target.toString(), "occupied"))
        assertTrue(Files.isSymbolicLink(occupied))

        assertEquals("ok", LuaFileUtil.copyNewChild(source.toString(), target.toString(), "alias"))
        assertTrue(LuaFileUtil.removeCopiedTree(source.toString(), target.toString(), "alias"))
        assertFalse(Files.exists(source, LinkOption.NOFOLLOW_LINKS))
        assertEquals(referent, Files.readSymbolicLink(target.resolve("alias")))
        assertEquals("keep", referent.readText())
    }
}
