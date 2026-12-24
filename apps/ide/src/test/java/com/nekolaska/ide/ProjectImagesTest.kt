package com.nekolaska.ide

import com.nekolaska.io.FileMutationEngine
import com.nekolaska.language.RunSnapshot
import com.nekolaska.layout.ImageAsset
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.concurrent.CancellationException

class ProjectImagesTest {
    @get:Rule val temp = TemporaryFolder(System.getenv("NELUAJ_TEST_TEMP")?.let(::File))
    private val root by lazy { temp.newFolder("demo").canonicalFile }
    private val images by lazy { ProjectImages(root) }
    private val sample = byteArrayOf(-1, 2, 3, 4)

    private fun file(path: String, data: ByteArray = sample) = root.resolve(path).apply {
        parentFile!!.mkdirs()
        writeBytes(data)
    }

    @Test fun importUsesDecodedExtensionWithoutDoublingTypedSuffixes() {
        assertEquals("my.icon.png", ProjectImages.importName("my.icon.PNG", "png"))
        assertEquals("icon.jpg", ProjectImages.importName("icon.JPEG", "jpg"))
        assertEquals("icon.webp", ProjectImages.importName("icon.png", "webp"))
        assertEquals("logo.v1.png", ProjectImages.importName("logo.v1", "png"))
    }

    @Test fun onlyPublicImagesUnderAssetsAreListedWithoutReadingUnrelatedSource() {
        assertEquals(emptyList<String>(), images.list())
        assertFalse(root.resolve("assets").exists())
        val expected = listOf("assets/a.jpg", "assets/b.JPEG", "assets/ui/photo.webp", "assets/星空.PNG")
        for (path in expected.reversed()) file(path)
        for (path in listOf("main.lua", "icon.png", "res/icon.png", "assets/README.txt", "assets/cache/test.png",
            "assets/.history/test.png", "assets/.image.jpg", "assets/anim.gif")) file(path)
        file("assets/empty.png", byteArrayOf())
        assertEquals(expected, images.list())
        for (name in expected) {
            val item = images.read(name)
            assertEquals(name, item.path)
            assertArrayEquals(sample, item.bytes)
            assertTrue(images.current(item))
        }
    }

    @Test fun importPublishesAnIndependentVersionAndNeverOverwritesAnySpelling() {
        val source = sample.clone()
        val item = images.add("Icon.png", source)
        source.fill(0)
        assertArrayEquals(sample, item.bytes)
        assertEquals("assets/Icon.png", item.path)
        assertEquals(listOf(item.path), images.list())
        assertTrue(images.current(item))
        for (name in listOf("icon.PNG", "Icon.png")) {
            assertThrows(Exception::class.java) { images.add(name, byteArrayOf(98)) }
        }
        assertArrayEquals(sample, root.resolve(item.path).readBytes())
        assertFalse(images.current(item.copy(version = "stale")))
        assertFalse(images.current(item.copy(bytes = byteArrayOf(1))))
        file(item.path, byteArrayOf(0, 1, 2, 3))
        assertFalse(images.current(item))
        assertNotEquals(item.version, images.read(item.path).version)
        assertTrue(root.resolve(item.path).delete())
        assertFalse(images.current(item))
    }

    @Test fun invalidAndPrivatePathsAreRejectedBeforeCreatingAnything() {
        val invalid = listOf("../outside.png", "sub/icon.png", "a\\icon.png", "icon.png ", "NUL.png",
            ".hidden.png", "icon.gif", "bad:icon.png", "x".repeat(230) + ".png", "星".repeat(90) + ".png")
        for (name in invalid) assertThrows(name, Exception::class.java) { images.add(name, sample) }
        assertThrows(Exception::class.java) { images.add("empty.webp", byteArrayOf()) }
        assertThrows(Exception::class.java) { images.add("big.png", ByteArray(ImageAsset.MAX_BYTES + 1)) }
        assertFalse(root.resolve("assets").exists())
        file("outside.png")
        file("assets/cache/icon.png")
        for (path in listOf("outside.png", "assets/../outside.png", "assets/cache/icon.png", "assets//icon.png",
            root.resolve("outside.png").path, "ASSETS/icon.png")) {
            assertThrows(path, Exception::class.java) { images.read(path) }
        }
    }

    @Test fun directoriesAndCaseVariantsAreNotDestinations() {
        val existing = root.resolve("assets/button.png")
        assertTrue(existing.mkdirs())
        assertThrows(Exception::class.java) { images.add("BUTTON.PNG", sample) }
        assertTrue(existing.isDirectory)
        val alternate = temp.newFolder("other")
        assertTrue(alternate.resolve("Assets").mkdir())
        val wrong = ProjectImages(alternate)
        assertThrows(Exception::class.java) { wrong.add("icon.png", sample) }
        assertTrue(alternate.resolve("Assets").list()!!.isEmpty())
    }

    @Test fun identicalBytesInReplacedAssetOrProjectDirectoriesAreStale() {
        val original = images.add("icon.png", sample)
        val before = root.resolve("assets")
        Files.move(before.toPath(), root.resolve("old").toPath())
        file(original.path)
        assertFalse(images.current(original))
        assertThrows(Exception::class.java) { images.add("another.png", sample) }
        val next = ProjectImages(root)
        val selected = next.read(original.path)
        Files.move(root.toPath(), temp.root.resolve("old-project").toPath())
        file(original.path)
        assertFalse(next.current(selected))
        assertThrows(Exception::class.java) { next.add("another.png", sample) }
        assertFalse(root.resolve("assets/another.png").exists())
    }

    @Test fun permitsTheImageByteLimitAndCountsOtherResourcesAndConfigBeforeAdding() {
        val big = ByteArray(ImageAsset.MAX_BYTES) { 7 }
        val selected = images.add("full.png", big)
        assertArrayEquals(big, selected.bytes)
        file("nelua.json", "{}".toByteArray())
        val count = RunSnapshot.TOTAL_ASSETS / ImageAsset.MAX_BYTES
        for (i in 2..count) {
            val file = file("assets/data$i.bin")
            RandomAccessFile(file, "rw").use {
                it.setLength(ImageAsset.MAX_BYTES.toLong() - if (i == count) 2L else 0L)
            }
        }
        assertThrows(Exception::class.java) { images.add("extra.png", sample) }
        assertFalse(root.resolve("assets/extra.png").exists())
        assertTrue(images.current(selected))
        val changed = root.resolve(selected.path)
        RandomAccessFile(changed, "rw").use { it.setLength(ImageAsset.MAX_BYTES + 1L) }
        assertFalse(images.current(selected))
    }

    @Test fun cancellationAndMutationLockDoNotCreateFiles() {
        val token = FileMutationEngine.tryAcquire("other")
        assertTrue(token.isNotEmpty())
        try { assertThrows(Exception::class.java) { images.add("busy.png", sample) } }
        finally { FileMutationEngine.release(token) }
        Thread.currentThread().interrupt()
        try {
            assertThrows(CancellationException::class.java) { images.add("cancelled.png", sample) }
            assertThrows(CancellationException::class.java) { images.list() }
        } finally { Thread.interrupted() }
        assertFalse(root.resolve("assets").exists())
        assertTrue(images.current(images.add("ready.png", sample)))
    }

    @Test fun symbolicallyLinkedAssetRootsAreNeverReadOrWritten() {
        val outside = temp.newFolder("outside")
        outside.resolve("photo.jpg").writeBytes(sample)
        try { Files.createSymbolicLink(root.resolve("assets").toPath(), outside.toPath()) }
        catch (e: Exception) { org.junit.Assume.assumeNoException(e) }
        assertThrows(Exception::class.java) { images.list() }
        assertThrows(Exception::class.java) { images.read("assets/photo.jpg") }
        assertThrows(Exception::class.java) { images.add("new.png", sample) }
        assertEquals(listOf("photo.jpg"), outside.list()!!.toList())
    }
}
