package com.nekolaska.ide

import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ThirdPartyNoticeTest {
    @get:Rule val temp = TemporaryFolder()

    private val common = linkedMapOf(
        "assets/Sora-NOTICE.txt" to "来源\r\nhttps://example.org/source\r\n",
        "assets/Sora-LICENSE.txt" to "Sora license\n",
        "META-INF/LICENSE-luajvm.txt" to "luajvm license\n",
        "META-INF/LICENSE-lua.txt" to "Lua license\n",
        "META-INF/NeLua-Platform-NOTICE.txt" to "Platform notice\n",
        "assets/PackUi-NOTICE.txt" to "Pack notice\n",
        "META-INF/NeLua-Apache-2.0.txt" to "Apache license\n",
        "META-INF/NeLua-OpenJDK-KeyProtector-LICENSE.txt" to "GPL and Classpath exception\n"
    )

    private fun read(entries: Map<String, String>): List<ThirdPartyNotice> {
        val apk = temp.newFile()
        ZipOutputStream(apk.outputStream()).use { zip ->
            for ((path, text) in entries) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(text.toByteArray())
                zip.closeEntry()
            }
        }
        return ThirdPartyNotice.read(apk.path)
    }

    @Test fun vmShowsOnlyItsOwnNoticesWithoutNormalizingOriginalText() {
        val notices = read(common + ("assets/other/D8-LICENSE.txt" to "unrelated"))
        assertEquals(common.values.toList(), notices.map { it.text })
        assertFalse(notices.any { it.title.startsWith("D8") })
    }

    @Test fun hybridShowsCompleteBundledLicenseAndFlagsMissingCopies() {
        val hybrid = common + ("r8-version.properties" to "version")
        val notice = "D8\n" + "included license\n".repeat(2500)
        val rows = read(hybrid + mapOf("assets/D8-LICENSE.txt" to notice,
            "nelua-notices/R8-libraries.txt" to "upstream", "nelua-notices/Protobuf.txt" to "protobuf",
            "nelua-notices/ASM.txt" to "asm", "nelua-notices/ECJ.txt" to "ecj"))
        assertEquals(notice, rows.single { it.title.startsWith("D8") }.text)
        assertEquals("upstream", rows.single { it.title.startsWith("R8") }.text)
        assertEquals("protobuf", rows.single { it.title == "Protocol Buffers" }.text)
        assertEquals("asm", rows.single { it.title.startsWith("ASM") }.text)
        assertEquals("ecj", rows.single { it.title.startsWith("ECJ") }.text)
        val missing = read(hybrid - "META-INF/LICENSE-lua.txt")
        assertTrue(missing.single { it.title.startsWith("D8") }.text.contains("缺少"))
        assertTrue(missing.single { it.title.startsWith("ECJ") }.text.contains("缺少"))
        assertTrue(missing.single { it.title.startsWith("ASM") }.text.contains("缺少"))
        assertTrue(missing.single { it.title == "Lua" }.text.contains("缺少"))
        assertTrue(missing.any { it.text == common["META-INF/LICENSE-luajvm.txt"] })
    }
}
