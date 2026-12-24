package com.nekolaska.ide

import com.nekolaska.language.RunSnapshot
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CancellationException
import javax.net.ssl.HttpsURLConnection

internal enum class MavenRepository(val label: String, val base: String) {
    CENTRAL("Maven Central", "https://repo.maven.apache.org/maven2/"),
    GOOGLE("Google Maven", "https://dl.google.com/dl/android/maven2/")
}

/** One fixed origin per import, including parents and transitive dependencies. */
internal class MavenDownload(
    private val repository: MavenRepository,
    private val cancelled: () -> Boolean,
    private val open: (URL) -> HttpURLConnection = { it.openConnection() as HttpsURLConnection }
) {
    private val started = System.nanoTime()
    private var remaining = RunSnapshot.LIBRARY_TOTAL + 2 * 1024 * 1024
    private var requests = 0

    private fun checkActive() {
        if (cancelled() || Thread.currentThread().isInterrupted) throw CancellationException()
        require(System.nanoTime() - started < 120_000_000_000L) { "本次 Maven 下载已超时" }
    }

    fun read(path: String, maxBytes: Int): ByteArray {
        checkActive()
        require(path.length in 1..512 && path.split('/').all { segment.matches(it) && ".." !in it } &&
            path.substringAfterLast('.', "") in extensions) { "Maven 仓库路径无效" }
        val limit = minOf(remaining, maxBytes, RunSnapshot.LIBRARY_LIMIT)
        require(limit > 0 && ++requests <= 48) { "Maven 下载超过限额" }
        val connection = open(URL(repository.base + path))
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 8000
            connection.readTimeout = 10000
            connection.useCaches = false
            connection.setRequestProperty("Accept-Encoding", "identity")
            val status = connection.responseCode
            checkActive()
            require(status == 200) { "${repository.label} 返回 HTTP $status，$path" }
            val declared = connection.contentLengthLong
            require(declared <= limit && declared != 0L) { "$path 为空或超过大小限制" }
            require(connection.contentEncoding?.equals("identity", true) != false) { "Maven 响应编码无效" }
            val result = ByteArrayOutputStream(if (declared > 0) declared.toInt() else minOf(limit, 8192))
            connection.inputStream.use { input ->
                val chunk = ByteArray(8192)
                while (true) {
                    checkActive()
                    val count = input.read(chunk, 0, minOf(chunk.size, limit - result.size() + 1))
                    if (count < 0) break
                    require(count > 0 && result.size() + count <= limit) { "$path 超过大小限制" }
                    result.write(chunk, 0, count)
                }
            }
            checkActive()
            require(result.size() > 0 && (declared < 0 || declared == result.size().toLong())) { "$path 下载不完整" }
            remaining -= result.size()
            return result.toByteArray()
        } finally {
            connection.disconnect()
        }
    }

    private companion object {
        val segment = Regex("[A-Za-z0-9_][A-Za-z0-9_.-]*")
        val extensions = setOf("pom", "jar", "aar")
    }
}
