package com.nekolaska.ide

import com.nekolaska.language.ApplicationModules
import com.nekolaska.language.RunSnapshot
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.ByteOrder.LITTLE_ENDIAN
import java.util.concurrent.CancellationException
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class ProjectArchiveTest {
    @get:Rule val temp = TemporaryFolder(System.getenv("NELUAJ_TEST_TEMP")?.let(::File))
    private val parent by lazy { temp.newFolder("Projects").canonicalFile }
    private val main = "main.lua" to "\ufeff-- 🌕\r\nreturn require('src.data')".toByteArray()
    private val config = "nelua.json" to "{ // 待修复".toByteArray()
    private val required = listOf(main, config)

    @Test fun platformCacheAliasWorksButScratchSymlinksAreRejected() {
        val real = temp.newFolder("cache").canonicalFile
        val alias = real.resolveSibling("platform-cache")
        try {
            Files.createSymbolicLink(alias.toPath(), real.toPath())
        } catch (e: java.nio.file.FileSystemException) {
            org.junit.Assume.assumeNoException(e)
        }
        val dir = ProjectArchive.scratchDirectory(alias)
        assertEquals(real.resolve("project-zips"), dir)
        val archive = File.createTempFile("transfer-", ".zip", dir)
        ProjectArchive.prepare(source(required), archive) { false }
        assertTrue(ProjectArchive.importZip(archive, parent, "Imported") { false }.resolve("main.lua").isFile)
        val other = temp.newFolder("other").canonicalFile
        Files.createSymbolicLink(other.resolve("project-zips").toPath(), dir.toPath())
        assertThrows(Exception::class.java) { ProjectArchive.scratchDirectory(other) }
    }

    @Test fun backupReadbackDistinguishesUnavailableFromCorruptionAndDetectsChangedScratchFile() {
        val archive = temp.newFile()
        val prepared = ProjectArchive.prepare(source(required), archive) { false }
        val bytes = archive.readBytes()
        fun verify(content: ByteArray) = prepared.verify({ false }) { content.inputStream() }
        assertEquals(ProjectArchive.Verification.MATCH, verify(bytes))
        assertEquals(ProjectArchive.Verification.DIFFERENT, verify(bytes.copyOf(bytes.size - 1)))
        assertEquals(ProjectArchive.Verification.DIFFERENT, verify(bytes + byteArrayOf(1)))
        assertEquals(ProjectArchive.Verification.UNAVAILABLE, prepared.verify({ false }) { null })
        assertEquals(ProjectArchive.Verification.UNAVAILABLE, prepared.verify({ false }) { throw SecurityException() })
        assertThrows(CancellationException::class.java) {
            prepared.verify({ true }) { throw AssertionError("must not open") }
        }
        bytes[0] = (bytes[0].toInt() xor 1).toByte()
        archive.writeBytes(bytes)
        assertEquals(ProjectArchive.Verification.DIFFERENT, prepared.verify({ false }) { archive.inputStream() })
    }

    @Test fun restoreCountsOnlyFilesAndReportsFilteredMembersInsideWrapper() {
        val entries = required + listOf("lib/" to byteArrayOf(), "lib/a.lua" to "return 1".toByteArray(),
            "keys/test.txt" to byteArrayOf(), ".cache" to byteArrayOf(), "sign.p12" to byteArrayOf())
        val archive = zip(entries.map { "project/" + it.first to it.second })
        val restored = ProjectArchive.restore(archive, com.nekolaska.io.AuthorizedProjectDirectory(parent.path),
            "Restored") { false }
        assertEquals(ProjectArchive.Summary(3, 3), restored.summary)
        assertTrue(restored.root.resolve("lib/a.lua").isFile)
        assertFalse(restored.root.resolve("keys").exists())
    }

    private fun zip(entries: List<Pair<String, ByteArray>>, stored: Boolean = false): File {
        val file = temp.newFile()
        ZipOutputStream(file.outputStream()).use { zip ->
            for ((name, bytes) in entries) {
                val entry = ZipEntry(name)
                if (stored) {
                    entry.method = ZipEntry.STORED
                    entry.size = bytes.size.toLong()
                    entry.compressedSize = entry.size
                    entry.crc = CRC32().apply { update(bytes) }.value
                }
                zip.putNextEntry(entry)
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return file
    }

    private fun source(entries: List<Pair<String, ByteArray>>) = temp.newFolder().canonicalFile.apply {
        for ((name, bytes) in entries) resolve(name).also { it.parentFile!!.mkdirs() }.writeBytes(bytes)
    }

    private fun rejected(archive: File) {
        assertThrows(Exception::class.java) { ProjectArchive.importZip(archive, parent, "New") { false } }
        assertEquals(emptyList<String>(), parent.list()!!.toList())
    }

    @Test fun replacingWorkspaceWhilePickerIsOpenDoesNotRetargetImport() {
        val archive = zip(required)
        val selected = com.nekolaska.io.AuthorizedProjectDirectory(parent.path)
        Files.move(parent.toPath(), parent.resolveSibling("Previous").toPath())
        assertTrue(parent.mkdir())
        assertTrue(runCatching { ProjectArchive.importZip(archive, selected, "New") { false } }.isFailure)
        assertTrue(parent.list()!!.isEmpty())
        assertTrue(parent.resolveSibling("Previous").list()!!.isEmpty())
    }

    @Test fun portableCopyPreservesOriginalBytesAndLeavesRepairableConfigurationUninterpreted() {
        val entries = required + listOf(
            "src/data.lua" to "return { password = '演示' }\r\n".toByteArray(),
            "README.md" to "-- -----BEGIN RSA PRIVATE KEY-----".toByteArray(),
            "assets/星图.bin" to byteArrayOf(0, 1, -1, 0, 3),
            "res/values/strings.xml" to "<resources/>".toByteArray(),
            "empty.txt" to byteArrayOf()
        )
        val ignored = listOf(".git/config", "history/copy.lua", "release.p12", "credentials.json", "src/task.tmp")
        val original = source(entries + ignored.map { it to byteArrayOf(-1, 0) })
        val archive = temp.newFile()
        assertEquals(ProjectArchive.Summary(entries.size, ignored.size), ProjectArchive.export(original, archive) { false })
        ZipFile(archive).use { zip ->
            assertEquals(entries.map { it.first }.toSet(), zip.entries().asSequence().map { it.name }.toSet())
        }
        val copy = ProjectArchive.importZip(archive, parent, "新项目") { false }
        for ((path, bytes) in entries) assertArrayEquals(path, bytes, copy.resolve(path).readBytes())
        for (name in ignored) {
            assertFalse(copy.resolve(name).exists())
            assertTrue(original.resolve(name).isFile)
        }
    }

    @Test fun singleWrapperAndStoredEntriesAreAcceptedButNeverReplaceAnExistingProject() {
        val wrapper = listOf("Demo/" to byteArrayOf(), "Demo/assets/" to byteArrayOf(),
            "Demo/.git/config" to byteArrayOf(), "Demo/debug.key" to byteArrayOf(0),
            "Demo/assets/icon.png" to byteArrayOf(-1, 1, 2)) + required.map { "Demo/" + it.first to it.second }
        val archive = zip(wrapper, stored = true)
        val copy = ProjectArchive.importZip(archive, parent, "New") { false }
        assertArrayEquals(main.second, copy.resolve("main.lua").readBytes())
        assertArrayEquals(byteArrayOf(-1, 1, 2), copy.resolve("assets/icon.png").readBytes())
        assertFalse(copy.resolve(".git").exists())
        assertFalse(copy.resolve("debug.key").exists())
        copy.resolve("main.lua").writeText("keep")
        assertThrows(Exception::class.java) { ProjectArchive.importZip(archive, parent, "New") { false } }
        assertEquals("keep", copy.resolve("main.lua").readText())
        assertEquals(listOf("New"), parent.list()!!.toList())
    }

    @Test fun everyPathIsValidatedIncludingSkippedNamesAndImpliedDirectories() {
        val invalid = listOf("../escape.lua", "src/../escape", "/outside", "D:/escape", "a\\b.lua",
            ".git/../escape", "src//a.lua", "nul.txt", "src/./a.lua", "MAIN.lua", "main.lua/sub", "main.lua/")
        for (name in invalid) rejected(zip(required + (name to byteArrayOf())))
        rejected(zip(required + listOf("src/a.lua" to byteArrayOf(), "Src/b.lua" to byteArrayOf())))
        rejected(zip(required + listOf("src/a.lua" to byteArrayOf(), "src" to byteArrayOf())))
        assertFalse(temp.root.resolve("escape.lua").exists())
    }

    @Test fun requiresAProjectRootAndRejectsAmbiguousOrMixedWrappers() {
        fun wrapped(name: String) = required.map { name + "/" + it.first to it.second }
        rejected(zip(listOf(main, "lib/init.lua" to byteArrayOf())))
        rejected(zip(wrapped("Demo") + listOf("Other/main.lua" to main.second, "Other/init.lua" to byteArrayOf())))
        rejected(zip(listOf(config, "lib/main.lua" to main.second)))
        rejected(zip(wrapped("Demo") + wrapped("Other")))
        rejected(zip(wrapped("Demo") + ("outside.txt" to byteArrayOf())))
        rejected(zip(wrapped(".secret")))
        rejected(zip(wrapped("history")))
    }

    @Test fun legacyZipPreservesConfigurationUntilExplicitMigration() {
        val init = "app_name='Demo'\npackage_name='org.demo.app'\nver_code='1'".toByteArray()
        val files = listOf(main, "init.lua" to init)
        val target = com.nekolaska.io.AuthorizedProjectDirectory(parent.path)
        for (prefix in listOf("", "Demo/")) {
            val archive = zip(files.map { prefix + it.first to it.second })
            val restored = ProjectArchive.restore(archive, target, "Demo${prefix.length}") { false }
            assertTrue(restored.legacy)
            assertFalse(restored.root.resolve("nelua.json").exists())
            assertArrayEquals(init, restored.root.resolve("init.lua").readBytes())
            val review = com.nekolaska.home.LegacyProjectCopy.inspect(restored.root)
            assertEquals("org.demo.app", review.packageName)
        }
        assertFalse(ProjectArchive.restore(zip(files + config), target, "Both") { false }.legacy)
    }

    @Test fun legacyZipRejectsSecretsButCopiesLargeTextOutsideTheCompilerBudget() {
        rejected(zip(listOf(main, "init.lua" to "password='secret'".toByteArray())))
        val data = ByteArray(ApplicationModules.MAX_BYTES + 1) { 32 }
        val huge = zip(listOf(main, "init.lua" to "package_name='org.demo.app'".toByteArray(),
            "mods/model.lua" to data))
        val original = ProjectArchive.importZip(huge, parent, "Large") { false }
        val review = com.nekolaska.home.LegacyProjectCopy.inspect(original)
        assertTrue(review.summary.contains("mods/model.lua"))
        val copy = com.nekolaska.home.LegacyProjectCopy.create(review)
        assertArrayEquals(data, copy.resolve("mods/model.lua").readBytes())
        val saved = temp.newFile()
        ProjectArchive.prepare(copy, saved) { false }
        val restored = ProjectArchive.importZip(saved, parent, "Restored") { false }
        assertArrayEquals(data, restored.resolve("mods/model.lua").readBytes())
    }

    @Test fun bytecodeUnknownExecutablesAndEmbeddedPrivateKeysAreBlockedInBothDirections() {
        val key = "-----BEGIN PRIVATE KEY-----\nsample\n-----END PRIVATE KEY-----\n" +
            "-----BEGIN RSA PRIVATE KEY-----\n" + "A".repeat(60) + "\n-----END RSA PRIVATE KEY-----"
        val invalid = listOf("module.luac" to byteArrayOf(1), "classes.dex" to byteArrayOf(1),
            "assets/file.bin" to byteArrayOf(-54, -2, -70, -66), "data.txt" to key.toByteArray(),
            "module.lua" to "\ufeff\u001bLua".toByteArray(), "module.lua" to byteArrayOf(-1),
            "assets/modules.list" to byteArrayOf())
        for (item in invalid) {
            rejected(zip(required + item))
            val root = source(required + item)
            val target = temp.newFile()
            assertThrows(Exception::class.java) { ProjectArchive.export(root, target) { false } }
        }
    }

    @Test fun enforcesFileAndArchiveBudgetsIncludingFilesThatWouldBeSkipped() {
        rejected(zip(required + ("src/file.lua" to ByteArray(RunSnapshot.ASSET_BYTES + 1) { 32 })))
        rejected(zip(listOf(main, "nelua.json" to ByteArray(65537) { 32 })))
        rejected(zip(required + (1..ApplicationModules.MAX_MODULES).map { "file$it.lua" to byteArrayOf() }))
        rejected(zip(required + (".ignored" to ByteArray(RunSnapshot.ASSET_BYTES + 1))))
        val archive = temp.newFile()
        RandomAccessFile(archive, "rw").use { it.setLength(ProjectArchive.MAX_ZIP_BYTES + 1L) }
        rejected(archive)
    }

    /** Test archives have no EOCD comment, so the directory offset is six bytes from the end. */
    private fun corrupt(file: File, edit: (ByteBuffer, Int) -> Unit): File {
        val bytes = file.readBytes()
        val buffer = ByteBuffer.wrap(bytes).order(LITTLE_ENDIAN)
        edit(buffer, buffer.getInt(bytes.size - 6))
        return temp.newFile().apply { writeBytes(bytes) }
    }

    @Test fun localAndCentralClaimsMustAgreeAndNoMemberMayBeEncryptedOrALink() {
        val valid = zip(required)
        rejected(temp.newFile().apply { writeBytes(valid.readBytes().dropLast(22).toByteArray()) })
        rejected(corrupt(valid) { b, p -> b.putInt(p + 16, 1) })
        rejected(corrupt(valid) { b, _ -> b.put(30, 'x'.code.toByte()) })
        rejected(corrupt(valid) { b, p ->
            b.putShort(p + 8, (b.getShort(p + 8).toInt() or 1).toShort())
            b.putShort(6, (b.getShort(6).toInt() or 1).toShort())
        })
        rejected(corrupt(valid) { b, p -> b.putShort(p + 40, 0xa000.toShort()) })
        rejected(corrupt(valid) { b, p -> b.putInt(p + 42, 1) })
        rejected(corrupt(valid) { b, p -> b.putInt(p + 24, Int.MAX_VALUE) })
        rejected(corrupt(valid) { b, p -> b.putInt(p + 24, main.second.size - 1) })
        rejected(corrupt(valid) { b, _ -> b.putInt(14, 1) })
    }

    @Test fun verifiesActualDataEvenWhenTheLastEntryIsFiltered() {
        val archive = zip(required + ("debug.key" to byteArrayOf(1, 2, 3)), stored = true)
        rejected(corrupt(archive) { b, p -> b.put(p - 1, 5.toByte()) })
    }

    @Test fun duplicateDeclarationsAreRejectedEvenWhenIdenticalAndHidden() {
        val archive = zip(listOf(".a" to byteArrayOf(), ".b" to byteArrayOf()) + required, stored = true)
        rejected(corrupt(archive) { b, p ->
            val second = p + 46 + 2
            b.put(second + 47, 'a'.code.toByte())
            b.put(b.getInt(second + 42) + 31, 'a'.code.toByte())
        })
    }

    @Test fun cancellationCleansBothStagingAndNewlyReservedDirectories() {
        val archive = zip(required)
        for (staging in listOf(true, false)) {
            assertThrows(CancellationException::class.java) {
                ProjectArchive.importZip(archive, parent, "New") {
                    parent.listFiles()!!.any {
                        if (staging) it.name.startsWith(".neluaj-stage-") && it.resolve("main.lua").exists()
                        else it.name == "New" && it.resolve("nelua.json").exists()
                    }
                }
            }
            assertEquals(emptyList<String>(), parent.list()!!.toList())
        }
    }

    @Test fun exportRejectsOccupiedOrInTreeTargetsAndInvalidatesAChangedSource() {
        val root = source(required)
        val occupied = temp.newFile().apply { writeText("keep") }
        assertThrows(Exception::class.java) { ProjectArchive.export(root, occupied) { false } }
        assertEquals("keep", occupied.readText())
        val inside = root.resolve("copy.zip").apply { createNewFile() }
        assertThrows(Exception::class.java) { ProjectArchive.export(root, inside) { false } }
        assertEquals(0L, inside.length())
        assertTrue(inside.delete())
        val archive = temp.newFile()
        assertThrows(CancellationException::class.java) { ProjectArchive.export(root, archive) { true } }
        var changed = false
        assertThrows(IllegalStateException::class.java) {
            ProjectArchive.export(root, archive) {
                if (!changed && archive.length() > 0L) {
                    changed = true
                    root.resolve("main.lua").writeText("return 'new'")
                }
                false
            }
        }
        assertTrue(changed)
    }
}
