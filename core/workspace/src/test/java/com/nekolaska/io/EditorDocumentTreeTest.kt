package com.nekolaska.io

import org.junit.Assert.*
import org.junit.Assume.assumeNoException
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.attribute.FileTime

class EditorDocumentTreeTest {
    @get:Rule val temp = TemporaryFolder()
    private val root by lazy { temp.newFolder("sample").canonicalFile }
    private val docs by lazy { EditorDocuments(temp.newFolder("state").canonicalFile, root) }
    private val tree get() = docs.tree

    @Test fun metadataOnlyListsOneFolderWithDirectoriesBeforeSources() {
        val layout = root.resolve("layout").apply { mkdir() }
        val first = layout.resolve("main.lua").apply { writeText("return {}") }
        root.resolve("z").mkdir()
        for (file in listOf("README", "App.kt", "icon.png", "main.lua", "a.TXT", "nelua.json", "guide.MD", "code.luac"))
            root.resolve(file).writeText("sample")
        root.resolve("raw.lua").writeBytes(byteArrayOf(0x1b, 0, 1))
        RandomAccessFile(root.resolve("large.txt"), "rw").use { it.setLength(FileMutationEngine.MAX_BYTES + 1L) }
        val rows = tree.list()
        assertEquals(listOf("layout", "z", "a.TXT", "App.kt", "guide.MD", "main.lua", "nelua.json", "raw.lua", "README"),
            rows.map { it.relative })
        assertTrue(rows.take(2).all { it.directory })
        assertTrue(rows.drop(2).none { it.directory })
        assertThrows(IOException::class.java) { docs.open(root.resolve("raw.lua")) }
        assertEquals(listOf(EditorDocumentTree.Entry(first, "layout/main.lua", false)), tree.list(layout))
        assertEquals("return {}", docs.open(first).text)
    }

    @Test fun privateAndUnsupportedChildrenAreBlockedEvenOutsideThePicker() {
        for (name in listOf(".neluaj-init.lock", ".save-123.tmp", ".history.lua", "credentials.JSON",
            "KEY.properties", "local.properties", "test.jks", "archive.zip", "native.so", "backup.lua~")) {
            val privateFile = root.resolve(name).apply { writeText("kept") }
            assertThrows(IllegalArgumentException::class.java) { docs.open(privateFile) }
            assertThrows(IllegalArgumentException::class.java) { docs.create(privateFile, "bad") }
            assertEquals("kept", privateFile.readText())
        }
        for (name in listOf(".git", ".mutation-123.stage", ".neluaj-stage-abc", "CACHE", "keystore", "history", "backups")) {
            val hidden = root.resolve(name).apply { mkdir() }
            val child = hidden.resolve("real.lua").apply { writeText("hidden") }
            assertThrows(IllegalArgumentException::class.java) { tree.list(hidden) }
            assertThrows(IllegalArgumentException::class.java) { docs.open(child) }
            assertThrows(IllegalArgumentException::class.java) { docs.create(hidden.resolve("extra.lua")) }
        }
        assertTrue(tree.list().isEmpty())
    }

    @Test fun newNamesAreSinglePortableComponentsAndNeverReplaceAnExistingPath() {
        val module = tree.createDirectory(root, "mod")
        val nested = tree.createDirectory(module, "data")
        assertEquals(nested, tree.list(module).single().file)
        val file = tree.newFile(nested, "rows.lua")
        assertFalse(file.exists())
        docs.create(file, "return {}")
        assertEquals("mod/data/rows.lua", tree.list(nested).single().relative)
        assertThrows(EditorDocumentConflict::class.java) { tree.createDirectory(root, "mod") }
        assertThrows(EditorDocumentConflict::class.java) { tree.createDirectory(nested, "rows.lua") }
        assertThrows(EditorDocumentConflict::class.java) { tree.newFile(nested, "rows.lua") }
        assertThrows(EditorDocumentConflict::class.java) { docs.create(nested.resolve("Rows.lua")) }
        assertEquals("return {}", file.readText())
        for (name in listOf("", ".", "..", "../x.lua", "x/y.lua", "x\\z.lua", "NUL.txt", "x.lua ",
            ".stage", "name:stream.lua", "a\nb", "a".repeat(256))) {
            assertThrows(IllegalArgumentException::class.java) { tree.newFile(root, name) }
            assertThrows(IllegalArgumentException::class.java) { tree.createDirectory(root, name) }
        }
        assertThrows(IllegalArgumentException::class.java) { tree.newFile(root, "x.dex") }
        assertThrows(IOException::class.java) { tree.newFile(root.resolve("missing"), "new.lua") }
        assertThrows(IOException::class.java) { tree.list(file) }
    }

    @Test fun authorizationIsSharedAndNoFolderCreationBypassesTheCoordinator() {
        val outside = temp.newFolder("another")
        assertThrows(IOException::class.java) { tree.list(outside) }
        assertThrows(IOException::class.java) { tree.createDirectory(outside, "nested") }
        assertThrows(IOException::class.java) { tree.newFile(outside, "module.lua") }
        val token = FileMutationEngine.tryAcquire("other")
        assertTrue(token.isNotEmpty())
        try {
            assertThrows(IOException::class.java) { tree.createDirectory(root, "child") }
            assertFalse(root.resolve("child").exists())
        } finally { FileMutationEngine.release(token) }
        assertTrue(tree.createDirectory(root, "child").isDirectory)
        val moved = outside.resolve("moved")
        Files.move(root.toPath(), moved.toPath())
        assertThrows(IOException::class.java) { tree.list() }
        Files.move(moved.toPath(), root.toPath())
        assertThrows(IOException::class.java) { docs.create(root.resolve("x.lua")) }
    }

    @Test fun replacedFolderNeedsFreshSelectionEvenWithIdenticalText() {
        val directory = tree.createDirectory(root, "mod")
        val file = directory.resolve("data.json").apply { writeText("{}") }
        val opened = docs.open(tree.list(directory).single().file)
        val target = tree.newFile(directory, "new.lua")
        Files.move(directory.toPath(), root.resolve("moved").toPath())
        assertTrue(directory.mkdir())
        file.writeText("{}")
        // Windows providers can report a null file key and a low-resolution creation time.
        if (System.getProperty("os.name", "").startsWith("Windows"))
            Files.setAttribute(directory.toPath(), "basic:creationTime", FileTime.fromMillis(1700000000000L))
        assertThrows(EditorDocumentConflict::class.java) { docs.open(file) }
        assertThrows(EditorDocumentConflict::class.java) { docs.save(opened, "[]", 0) }
        assertThrows(EditorDocumentConflict::class.java) { docs.create(target) }
        assertThrows(EditorDocumentConflict::class.java) { tree.createDirectory(directory, "nested") }
        assertEquals("{}", file.readText())
        tree.list(directory)
        assertThrows(EditorDocumentConflict::class.java) { docs.save(opened, "[]", 0) }
        assertTrue(tree.createDirectory(directory, "nested").isDirectory)
    }

    @Test fun hiddenItemsCountTowardTheScanBudget() {
        val full = List(EditorDocumentTree.MAX_CHILDREN) { root.resolve(".skip-$it").toPath() }
        assertEquals(full, EditorDocumentTree.boundedChildren(full))
        assertThrows(IOException::class.java) {
            EditorDocumentTree.boundedChildren(full + listOf(root.resolve(".too-many").toPath()))
        }
    }

    @Test fun linkedFoldersAreNeverListedFollowedOrWritten() {
        val outside = temp.newFolder("separate")
        val alias = root.resolve("alias")
        try {
            Files.createSymbolicLink(alias.toPath(), outside.toPath())
        } catch (e: Exception) {
            assumeNoException("OS does not allow creating symlinks", e)
        }
        assertTrue(tree.list().isEmpty())
        assertThrows(IOException::class.java) { tree.list(alias) }
        assertThrows(IOException::class.java) { tree.createDirectory(alias, "child") }
        assertThrows(IOException::class.java) { docs.create(alias.resolve("bad.lua")) }
        assertTrue(outside.listFiles()!!.isEmpty())
    }
}
