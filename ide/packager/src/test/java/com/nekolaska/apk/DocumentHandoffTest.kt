package com.nekolaska.apk

import com.nekolaska.apk.DocumentHandoff.Status
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class DocumentHandoffTest {
    private val bytes = ByteArray(70_003) { it.toByte() }
    private val proof = DocumentHandoff(bytes.size.toLong(),
        MessageDigest.getInstance("SHA-256").digest(bytes).hexString())

    @Test fun backupNeverOpensAWriterForAnExistingOrUnreadableDestination() {
        val existing = bytes.inputStream()
        fun forbidden(): Nothing = throw AssertionError("unexpected truncation")
        assertFalse(proof.backup(bytes, {}, { existing }, ::forbidden))
        assertEquals(bytes.size - 1, existing.available())
        assertFalse(proof.backup(bytes, {}, { null }, ::forbidden))
        assertFalse(proof.backup(bytes, {}, { throw SecurityException() }, ::forbidden))
        assertThrows(CancellationException::class.java) {
            proof.backup(bytes, {}, { throw CancellationException() }, ::forbidden)
        }
    }

    @Test fun emptyBackupDestinationStillRequiresExactReadback() {
        val sink = ByteArrayOutputStream()
        assertTrue(proof.backup(bytes, {}, { sink.toByteArray().inputStream() }, { sink }))
        assertArrayEquals(bytes, sink.toByteArray())
        assertThrows(IllegalStateException::class.java) {
            proof.backup(bytes, {}, { byteArrayOf().inputStream() }, { ByteArrayOutputStream() })
        }
    }

    @Test fun exportRequiresExactReadbackAndDoesNotDrainTrailingData() {
        val sink = ByteArrayOutputStream()
        proof.write(bytes.inputStream(), sink) {}
        assertEquals(Status.VERIFIED, proof.verify({}) { sink.toByteArray().inputStream() })
        val longer = (bytes + ByteArray(2048)).inputStream()
        assertEquals(Status.DIFFERENT, proof.verify({}) { longer })
        assertEquals(2047, longer.available())
        assertEquals(Status.DIFFERENT, proof.verify({}) { bytes.inputStream(0, bytes.size - 1) })
        assertEquals(Status.UNREADABLE, proof.verify({}) { null })
        assertEquals(Status.UNREADABLE, proof.verify({}) { throw SecurityException() })
        assertThrows(CancellationException::class.java) {
            proof.verify({ throw CancellationException() }) { throw AssertionError("unexpected open") }
        }
    }

    @Test fun sameLengthReplacementAfterVerificationCannotBeConsumed() {
        assertEquals(bytes.size, proof.consume(bytes.inputStream()) { it.readBytes().size })
        val changed = bytes.copyOf().apply { this[lastIndex]++ }
        assertEquals(Status.DIFFERENT, proof.verify({}) { changed.inputStream() })
        assertThrows(IllegalStateException::class.java) {
            proof.consume(changed.inputStream()) { it.readBytes().size }
        }
    }
}
