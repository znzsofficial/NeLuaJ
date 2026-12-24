package com.nekolaska.apk

import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PackReceiptTest {
    @get:Rule val cache = TemporaryFolder()

    @Test fun cachedApkMustBeARegularFileInsideOutputs() {
        val dir = cache.newFolder("nelua-outputs")
        val apk = File(dir, "result.apk").apply { writeText("sample") }
        File(dir, "folder.apk").mkdir()
        val elsewhere = cache.newFile("outside.apk")
        assertEquals(apk, PackReceipt.cachedFile(cache.root, apk.name))
        for (invalid in listOf("../outside.apk", "..\\outside.apk", elsewhere.path, "gone.apk", "folder.apk"))
            assertThrows(IllegalArgumentException::class.java) { PackReceipt.cachedFile(cache.root, invalid) }
    }

    @Test fun reportsIncludeTheCurrentDigestsWithoutThePrivatePath() {
        val result = PhonePack.Result(File("private-path/result.apk"), "Demo",
            ApkIdentity("com.demo.example", "1.0", 1), "file-hash", "certificate-hash", codeSha256 = "a".repeat(64),
            platform = "最低 API 28，目标 API 35")
        assertEquals(listOf("build", "resign", "export"), PackReceipt.Stage.values().map { it.wire })
        for (stage in PackReceipt.Stage.values()) {
            val signed = stage != PackReceipt.Stage.BUILD
            val text = PackReceipt(result, signed).summary(stage)
            val type = if (signed) "用户 PKCS12 签名" else "实验签名"
            assertEquals("${stage.title}（$type）", text.lines().first())
            assertTrue(text.contains("file-hash") && text.contains("certificate-hash"))
            assertEquals("用户代码 SHA-256  ${result.codeSha256}", text.lines()[1])
            assertTrue(result.platform in text)
            assertFalse(text.contains("private-path"))
        }
    }
}
