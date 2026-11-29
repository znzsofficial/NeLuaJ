package com.nekolaska.ai

import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class AiModelCallsTest {
    @Test
    fun nativeHeadersDisableRedirectsForGetAndPostWhileOpenAiKeepsItsClientPolicy() {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            response(chain.request(), if (chain.followRedirects) 200 else 307, "".toResponseBody())
        }.build()
        val calls = AiModelCalls(client)
        val request = Request.Builder().url("https://gateway.example/v1/models").build()
        for (header in listOf("X-Api-Key", "x-goog-api-key")) {
            val native = request.newBuilder().header(header, "test-key").build()
            val post = native.newBuilder().post("{}".toRequestBody()).build()
            for (candidate in listOf(native, post)) {
                calls.newCall(candidate).execute().use { assertEquals(307, it.code) }
            }
        }
        val openAi = request.newBuilder().header("Authorization", "Bearer test-key").build()
        calls.newCall(openAi).execute().use { assertEquals(200, it.code) }
    }

    @Test
    fun readTimeoutAfterHeadersDeliversOneFailure() {
        val timeout = SocketTimeoutException("reading model list timed out")
        val body = object : ResponseBody() {
            private val source = object : Source {
                override fun read(sink: Buffer, byteCount: Long): Long = throw timeout
                override fun timeout() = Timeout.NONE
                override fun close() = Unit
            }.buffer()

            override fun contentType(): MediaType? = null
            override fun contentLength() = -1L
            override fun source() = source
        }
        val client = OkHttpClient.Builder().addInterceptor { chain -> response(chain.request(), 200, body) }.build()
        val calls = AiModelCalls(client)
        val request = Request.Builder().url("https://gateway.example/v1/models").build()
        val delivered = CountDownLatch(1)
        val count = AtomicInteger()
        var result: Result<Pair<Int, String>>? = null
        calls.readBody(calls.newCall(request)) {
            result = it
            count.incrementAndGet()
            delivered.countDown()
        }

        assertTrue(delivered.await(5, TimeUnit.SECONDS))
        assertEquals(1, count.get())
        assertFalse(result!!.isSuccess)
        assertEquals(timeout, result.exceptionOrNull())
    }

    private fun response(request: Request, code: Int, body: ResponseBody): Response = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message("Test response")
        .body(body)
        .build()
}
