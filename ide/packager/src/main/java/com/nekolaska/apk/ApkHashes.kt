package com.nekolaska.apk

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.security.MessageDigest

internal fun sha256(file: File, checkActive: () -> Unit): String = hashFile(file.toPath(), null, checkActive)

internal fun hashFile(
    source: Path, target: Path?, checkActive: () -> Unit, expectedSize: Long? = null,
    buffer: ByteArray = ByteArray(64 * 1024)
): String {
    require(buffer.isNotEmpty())
    val digest = MessageDigest.getInstance("SHA-256")
    Files.newInputStream(source, NOFOLLOW_LINKS).use { input ->
        target?.let { Files.newOutputStream(it, CREATE_NEW) }.use { output ->
            var remaining = expectedSize
            while (true) {
                checkActive()
                val length = input.read(buffer)
                if (length < 0) break
                if (remaining != null) {
                    remaining -= length
                    if (remaining < 0) throw IOException("File grew while copying: $source")
                }
                digest.update(buffer, 0, length)
                output?.write(buffer, 0, length)
            }
            if (remaining != null && remaining != 0L) throw IOException("File shrank while copying: $source")
        }
    }
    return digest.digest().hexString()
}

internal fun ByteArray.hexString(): String = buildString(size * 2) {
    val hex = "0123456789abcdef"
    for (byte in this@hexString) {
        val value = byte.toInt() and 0xff
        append(hex[value ushr 4])
        append(hex[value and 0x0f])
    }
}
