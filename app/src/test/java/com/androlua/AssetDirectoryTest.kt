package com.androlua

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class AssetDirectoryTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun siblingCreatesTheParentBeforeMkdirs() {
        val parent = temp.root.resolve("res/string")
        val loser = object : File(parent.path) {
            override fun mkdirs(): Boolean {
                // Reproduce the winning worker's write at the exact interleaving.
                ensureAssetDirectory(parent)
                parent.resolve("zh.lua").writeText("translated")
                return super.mkdirs()
            }
        }
        ensureAssetDirectory(loser)
        loser.resolve("init.lua").writeText("default")
        assertEquals("default", parent.resolve("init.lua").readText())
        assertEquals("translated", parent.resolve("zh.lua").readText())
    }

    @Test fun existingFileIsNotAcceptedAsADirectory() {
        val file = temp.newFile("res").apply { writeText("kept") }
        assertThrows(IOException::class.java) { ensureAssetDirectory(file) }
        assertThrows(IOException::class.java) { ensureAssetDirectory(file.resolve("string")) }
        assertEquals("kept", file.readText())
    }
}
