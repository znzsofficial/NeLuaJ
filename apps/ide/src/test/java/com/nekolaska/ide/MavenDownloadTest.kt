package com.nekolaska.ide

import com.nekolaska.editor.MavenLock
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class MavenDownloadTest {
    private val path = "org/example/util/1/util-1.jar"
    private val bytes = byteArrayOf(1, 2, 3)
    private class Response(url: URL, val body: ByteArray) : HttpURLConnection(url) {
        var closed = false
        var status = 200
        var declared = -1L
        override fun connect() = Unit
        override fun disconnect() { closed = true }
        override fun usingProxy() = false
        override fun getResponseCode() = status
        override fun getContentLengthLong() = declared
        override fun getContentEncoding(): String? = null
        override fun getInputStream() = body.inputStream()
    }

    @Test fun singleOriginDoesNotAcceptUrlsRedirectsOrTraversal() {
        lateinit var connection: Response
        val downloader = MavenDownload(MavenRepository.CENTRAL, { false }) { url ->
            Response(url, bytes).also { connection = it }
        }
        for (bad in listOf("https://example.com/a.jar", "../x.jar", "/x.jar", "x%2Fy.jar", "a/b#x.jar", "a/b?c.jar"))
            assertThrows(IllegalArgumentException::class.java) { downloader.read(bad, 100) }
        assertArrayEquals(bytes, downloader.read(path, 3))
        assertEquals("https://repo.maven.apache.org/maven2/$path", connection.url.toString())
        assertFalse(connection.instanceFollowRedirects)
        assertTrue(connection.closed)
        val redirect = MavenDownload(MavenRepository.GOOGLE, { false }) { url ->
            Response(url, bytes).also { connection = it; it.status = 302 }
        }
        assertThrows(IllegalArgumentException::class.java) { redirect.read(path, 3) }
        assertTrue(connection.closed)
    }

    @Test fun rejectsUnknownLengthOverflowTruncatedResponsesAndCancellation() {
        var declaredLength = -1L
        var cancelled = false
        lateinit var connection: Response
        val download = MavenDownload(MavenRepository.GOOGLE, { cancelled }) { url ->
            Response(url, bytes).also { connection = it; it.declared = declaredLength }
        }
        assertThrows(IllegalArgumentException::class.java) { download.read(path, 2) }
        assertTrue(connection.closed)
        declaredLength = 5
        assertThrows(IllegalArgumentException::class.java) { download.read(path, 5) }
        assertTrue(connection.closed)
        cancelled = true
        assertThrows(CancellationException::class.java) { download.read(path, 5) }
    }

    @Test fun lockRejectsMutationAndConflictingVersionsAcrossBatches() {
        val sha = MavenLock.hash(bytes)
        fun lock(v: Int): Pair<String, ByteArray> {
            val (name, data) = MavenLock.create("GOOGLE", mapOf("libs/util-$v.jar" to ("org.example:util:$v" to sha)))
            return "libs/$name" to data
        }
        val files = mapOf("libs/util-1.jar" to bytes, "libs/util-2.jar" to bytes)
        assertEquals("org.example:util:1", MavenLock.verify(mapOf(lock(1)), files)["libs/util-1.jar"])
        assertThrows(IllegalArgumentException::class.java) {
            MavenLock.verify(mapOf(lock(1)), mapOf("libs/util-1.jar" to byteArrayOf(3, 2, 1)))
        }
        assertThrows(IllegalArgumentException::class.java) { MavenLock.verify(mapOf(lock(1), lock(2)), files) }
    }
}
