package com.nekolaska.ide

import com.nekolaska.io.FileMutationEngine
import com.nekolaska.editor.MavenLock
import com.nekolaska.language.RunSnapshot
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.FileTime
import java.util.concurrent.CancellationException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class LibraryImportTest {
    @get:Rule val temp = TemporaryFolder(System.getenv("NELUAJ_TEST_TEMP")?.let(::File))
    private val root by lazy { temp.newFolder("project").canonicalFile }
    private val importer by lazy { LibraryImport(root) }
    private val jar by lazy {
        val path = "demo/local/ImportedHelper.class"
        zip(path to requireNotNull(javaClass.getResourceAsStream("/$path")).use { it.readBytes() })
    }
    private val aar by lazy {
        zip("AndroidManifest.xml" to "<manifest/>".toByteArray(), "assets/library.txt" to "ok".toByteArray())
    }
    private val files get() = mapOf("libs/data.aar" to aar, "libs/api.jar" to jar)
    private fun pin(data: Map<String, ByteArray>) = MavenLock.create("CENTRAL", data.mapValues {
        "demo:${it.key.substringAfter('/').substringBefore('.')}:1" to MavenLock.hash(it.value)
    })

    @Test fun mavenReusesIdenticalFilesAndPublishesTheLockLast() {
        val api = importer.add("api.jar", jar)
        val (lock, data) = pin(files)
        val result = importer.addMaven(files, lock, data)
        assertEquals(listOf("data.aar", lock), result.map { it.name })
        assertTrue(importer.addMaven(files, lock, data).isEmpty())
        assertArrayEquals(jar, api.readBytes())
        assertArrayEquals(data, result.last().readBytes())
        val more = zip("AndroidManifest.xml" to "<manifest/>".toByteArray(),
            "assets/another.txt" to byteArrayOf(2))
        assertArrayEquals(more, importer.add("more.aar", more).readBytes())
    }

    @Test fun cancellationRollsBackOnlyThisBatchAndNeverReusedFiles() {
        val (lock, data) = pin(files)
        for (reuse in listOf(false, true)) {
            if (reuse) importer.add("api.jar", jar)
            assertThrows(CancellationException::class.java) {
                importer.addMaven(files, lock, data) { if (it == "libs/$lock") throw CancellationException() }
            }
            val names = root.resolve("libs").list().orEmpty().toList()
            assertEquals(if (reuse) listOf("api.jar") else emptyList(), names)
            if (reuse) assertArrayEquals(jar, root.resolve("libs/api.jar").readBytes())
        }
    }

    @Test fun rejectsPartialLocksChangedBytesAndExternalReplacementDuringRollback() {
        val (partial, data) = pin(files.filterKeys { it.endsWith("jar") })
        assertThrows(IllegalArgumentException::class.java) { importer.addMaven(files, partial, data) }
        val (lock, full) = pin(files)
        val wrong = files + ("libs/api.jar" to byteArrayOf(0))
        assertThrows(IllegalArgumentException::class.java) { importer.addMaven(wrong, lock, full) }
        val external = root.resolve("libs/api.jar")
        assertThrows(CancellationException::class.java) {
            importer.addMaven(files, lock, full) {
                if (it == "libs/$lock") {
                    external.writeText("external")
                    throw CancellationException()
                }
            }
        }
        assertEquals("external", external.readText())
        assertFalse(root.resolve("libs/data.aar").exists())
        assertThrows(IllegalArgumentException::class.java) { importer.addMaven(files, lock, full) }
    }

    private fun zip(vararg files: Pair<String, ByteArray>): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { out ->
            for ((path, data) in files) {
                out.putNextEntry(ZipEntry(path))
                out.write(data)
                out.closeEntry()
            }
        }
        return bytes.toByteArray()
    }

    @Test fun previewRejectsConflictsWithoutOverwritingOrAuthorizingJava() {
        val config = root.resolve("nelua.json").apply { writeText("""{"trustedJava":false}""") }
        val file = importer.add("Demo-1.0.jar", jar)
        assertEquals(root.resolve("libs/Demo-1.0.jar"), file)
        assertThrows(Exception::class.java) { importer.add("demo-1.0.jar", jar) }
        assertThrows(Exception::class.java) { importer.add("alias.jar", jar) }
        assertArrayEquals(jar, file.readBytes())
        assertEquals(listOf(file), file.parentFile.listFiles()!!.toList())
        assertEquals("""{"trustedJava":false}""", config.readText())
    }

    @Test fun aarIsCopiedIntactWithoutExtractingOrExecutingItsClasses() {
        val data = zip("AndroidManifest.xml" to """<manifest package="demo.local"/>""".toByteArray(),
            "classes.jar" to jar)
        val file = importer.add("demo.aar", data)
        assertArrayEquals(data, file.readBytes())
        assertEquals(listOf(file), root.walkTopDown().filter { it.isFile }.toList())
    }

    @Test fun invalidArchivesAndNamesLeaveNoFiles() {
        for (name in listOf("a/b.jar", "a\\b.jar", "../demo.jar", ".hidden.jar", "NUL.jar", "a.dex", "x.jar.tmp"))
            assertFalse(name, LibraryImport.validName(name))
        assertThrows(Exception::class.java) { importer.add("demo.jar", byteArrayOf(1, 2)) }
        assertThrows(Exception::class.java) { importer.add("demo.aar", jar) }
        assertTrue(root.listFiles()!!.isEmpty())
    }

    @Test fun localJavaAndAssetCollisionsFailBeforePublication() {
        val source = root.resolve("java/demo/local/ImportedHelper.java")
        source.parentFile.mkdirs()
        source.writeText("package demo.local; public class ImportedHelper {}")
        assertThrows(IllegalArgumentException::class.java) { importer.add("demo.jar", jar) }
        val file = root.resolve("assets/logo.txt")
        file.parentFile.mkdirs()
        file.writeText("original")
        val aar = zip("AndroidManifest.xml" to "<manifest/>".toByteArray(), "assets/logo.txt" to "lib".toByteArray())
        assertThrows(IllegalArgumentException::class.java) { importer.add("demo.aar", aar) }
        assertEquals("original", file.readText())
        assertFalse(root.resolve("libs").exists())
    }

    @Test fun inputSizeAndCancellationAreCheckedBeforePublication() {
        assertThrows(IllegalArgumentException::class.java) { LibraryImport.read(byteArrayOf().inputStream()) }
        assertThrows(IllegalArgumentException::class.java) {
            LibraryImport.read(ByteArray(RunSnapshot.LIBRARY_LIMIT + 1).inputStream())
        }
        assertThrows(CancellationException::class.java) {
            LibraryImport.read(jar.inputStream()) { throw CancellationException() }
        }
        val token = FileMutationEngine.tryAcquire("other")
        try {
            assertTrue(token.isNotEmpty())
            assertThrows(IllegalStateException::class.java) { importer.add("demo.jar", jar) }
        } finally { FileMutationEngine.release(token) }
        assertTrue(root.listFiles()!!.isEmpty())
    }

    @Test fun wrongCaseDirectoryIsRejected() {
        val directory = root.resolve("Libs")
        assertTrue(directory.mkdir())
        assertThrows(IllegalArgumentException::class.java) { importer.add("demo.jar", jar) }
        assertTrue(directory.listFiles()!!.isEmpty())
    }

    @Test fun changedRootIsRejected() {
        val live = importer
        assertTrue(root.renameTo(temp.root.resolve("before")))
        assertTrue(root.mkdir())
        // A Windows provider can expose no file key and reuse the old creation time
        // for a rapidly recreated name. Exercise the fallback with distinct identities.
        if (System.getProperty("os.name", "").startsWith("Windows"))
            Files.setAttribute(root.toPath(), "basic:creationTime", FileTime.fromMillis(1700000000000L))
        assertThrows(Exception::class.java) { live.add("demo.jar", jar) }
        assertTrue(root.listFiles()!!.isEmpty())
    }
}
