package com.androlua

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RetiredBundledAssetsTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun cleanupOnlyRemovesKnownBundledBytesAndCanBeRepeated() {
        val root = temp.root
        val previousLayout = """
            import JavaEditor "com.open.lua.widget.JavaEditor"

            return {
              JavaEditor,
              id="mEditor",
            }
        """.trimIndent()
        val layout = root.resolve("res/layout/java_layout.lua")
        layout.parentFile.mkdirs()
        layout.writeText(previousLayout)

        val customDex = root.resolve("libs/LuaString.dex")
        customDex.parentFile.mkdirs()
        val customBytes = ByteArray(2_416) { 42 }
        customDex.writeBytes(customBytes)
        val photo = root.resolve("libs/PhotoView.dex").apply { writeText("kept asset") }

        repeat(2) { removeRetiredBundledAssets(root) }

        assertFalse(layout.exists())
        assertArrayEquals(customBytes, customDex.readBytes())
        assertEquals("kept asset", photo.readText())
    }
}
