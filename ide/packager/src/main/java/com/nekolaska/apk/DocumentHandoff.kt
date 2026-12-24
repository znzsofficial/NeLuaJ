package com.nekolaska.apk

import java.io.InputStream
import java.io.OutputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.concurrent.CancellationException

/** SAF writes may succeed even when the provider retained fewer bytes. Do not trust reported lengths. */
internal class DocumentHandoff(private val size: Long, private val hash: String) {
    enum class Status { VERIFIED, DIFFERENT, UNREADABLE }

    fun write(input: InputStream, output: OutputStream, active: () -> Unit) {
        check(transfer(input, output, active)) { "原文件已改变" }
    }

    fun verify(active: () -> Unit, reopen: () -> InputStream?): Status {
        active()
        return try {
            val same = reopen()?.use { transfer(it, null, active) } ?: return Status.UNREADABLE
            if (same) Status.VERIFIED else Status.DIFFERENT
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            active()
            Status.UNREADABLE
        }
    }

    /** Never request a truncating stream for an existing backup. False means no write was attempted. */
    fun backup(bytes: ByteArray, active: () -> Unit, reopen: () -> InputStream?,
               create: () -> OutputStream?): Boolean {
        active()
        val empty = try {
            reopen()?.use { it.read() == -1 } == true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
        active()
        if (!empty) return false
        requireNotNull(create()).use { it.write(bytes) }
        check(verify(active, reopen) == Status.VERIFIED)
        return true
    }

    // A provider may replace a newly created backup while the password prompt is open.
    // The consumer must read the entire stream before its result can be used.
    fun <T> consume(input: InputStream, read: (InputStream) -> T): T {
        val digest = MessageDigest.getInstance("SHA-256")
        val value = read(DigestInputStream(input, digest))
        check(digest.digest().hexString() == hash) { "备份已改变" }
        return value
    }

    private fun transfer(input: InputStream, output: OutputStream?, active: () -> Unit): Boolean {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        var remaining = size
        while (remaining > 0) {
            active()
            val count = input.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
            if (count < 0) return false
            check(count != 0)
            digest.update(buffer, 0, count)
            output?.write(buffer, 0, count)
            remaining -= count
        }
        active()
        return input.read() == -1 && digest.digest().hexString() == hash
    }
}
