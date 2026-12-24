package com.nekolaska.ai

import android.annotation.SuppressLint
import com.androlua.LuaActivity
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.luaj.LuaFunction
import org.luaj.LuaString
import org.luaj.LuaValue
import org.luaj.LuaValue.FALSE
import org.luaj.LuaValue.NIL
import org.luaj.LuaValue.TRUE
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

private fun OkHttpClient.Builder.withAiTimeout(timeout: Long) =
    callTimeout(timeout, TimeUnit.SECONDS)
        .connectTimeout(timeout, TimeUnit.SECONDS)
        .readTimeout(timeout, TimeUnit.SECONDS)
        .writeTimeout(timeout, TimeUnit.SECONDS)

internal class AiModelCalls(private val client: OkHttpClient) {
    // OkHttp only strips Authorization on cross-origin redirects. Never let a
    // vendor API key or native request body follow a redirect automatically.
    private val noRedirects by lazy { client.newBuilder().followRedirects(false).build() }

    fun newCall(request: Request): Call {
        val nativeAuth = request.header("x-api-key") != null || request.header("x-goog-api-key") != null
        return (if (nativeAuth) noRedirects else client).newCall(request)
    }

    fun readBody(call: Call, done: (Result<Pair<Int, String>>) -> Unit) {
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = done(Result.failure(e))

            override fun onResponse(call: Call, response: Response) {
                // Once headers arrive, a body read failure will not be reported
                // via OkHttp's onFailure. Report either the body or its error.
                val result = try {
                    Result.success(response.use { it.code to it.body.string() })
                } catch (e: Exception) {
                    Result.failure(e)
                }
                done(result)
            }
        })
    }
}

/** Dedicated transport for agent model requests. It is intentionally separate
 * from LuaJ's general-purpose HTTP surface in org.luaj.android.okhttp. */
class AiHttpClient @JvmOverloads constructor(
    private val activity: LuaActivity,
    client: OkHttpClient = OkHttpClient.Builder().withAiTimeout(120).build()
) {
    private val currentStreamCall = AtomicReference<Call?>()
    private val calls = AiModelCalls(client)

    val unsafe by lazy {
        val trustAllCerts = arrayOf<TrustManager>(
            @SuppressLint("CustomX509TrustManager")
            object : X509TrustManager {
                @SuppressLint("TrustAllX509TrustManager")
                override fun checkClientTrusted(
                    chain: Array<out java.security.cert.X509Certificate>?,
                    authType: String?
                ) = Unit

                @SuppressLint("TrustAllX509TrustManager")
                override fun checkServerTrusted(
                    chain: Array<out java.security.cert.X509Certificate>?,
                    authType: String?
                ) = Unit

                override fun getAcceptedIssuers(): Array<out java.security.cert.X509Certificate> = arrayOf()
            }
        )
        AiHttpClient(
            activity,
            OkHttpClient.Builder().apply {
                withAiTimeout(120)
                sslSocketFactory(
                    SSLContext.getInstance("SSL").apply {
                        init(null, trustAllCerts, java.security.SecureRandom())
                    }.socketFactory,
                    trustAllCerts[0] as X509TrustManager
                )
                hostnameVerifier { _, _ -> true }
            }.build()
        )
    }

    fun cancelAll() {
        currentStreamCall.get()?.cancel()
    }

    fun get(
        url: String,
        headers: Map<String, String>? = null,
        callback: LuaFunction
    ) {
        val request = Request.Builder().url(url).get().headers(headerList(headers)).build()
        deliver(calls.newCall(request), callback)
    }

    fun postJson(
        url: String,
        body: String,
        headers: Map<String, String>? = null,
        callback: LuaFunction
    ) {
        deliver(calls.newCall(request(url, body, headers)), callback)
    }

    fun postJsonStream(
        url: String,
        body: String,
        headers: Map<String, String>? = null,
        onChunk: LuaFunction,
        onDone: LuaFunction
    ) {
        startStream(url, body, headers, null, onChunk, onDone)
    }

    class StreamHandle internal constructor(private val call: Call) {
        fun cancel() = call.cancel()
    }

    fun openModelStream(
        url: String,
        body: String,
        headers: Map<String, String>?,
        protocol: String,
        onChunk: LuaFunction,
        onDone: LuaFunction,
    ): StreamHandle = startStream(url, body, headers, protocol, onChunk, onDone)

    private fun startStream(
        url: String,
        body: String,
        headers: Map<String, String>?,
        protocol: String?,
        onChunk: LuaFunction,
        onDone: LuaFunction,
    ): StreamHandle {
        val call = calls.newCall(request(url, body, headers))
        currentStreamCall.set(call)
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                currentStreamCall.compareAndSet(call, null)
                finishError(onDone, "ERROR: ${e.message ?: "Network error"}")
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    if (!response.isSuccessful) {
                        val detail = response.use { it.body.string() }
                        finishError(onDone, "HTTP ${response.code}", detail)
                        return
                    }
                    val result = response.use {
                        val source = it.body.source()
                        val chunk: (String) -> Unit = { text -> deliverChunk(onChunk, text) }
                        when (protocol) {
                            "anthropic" -> readNativeModelStream(source, AnthropicStreamState(chunk))
                            "gemini" -> readNativeModelStream(source, GeminiStreamState(chunk))
                            "chat" -> readOpenAIModelStream(source, OpenAIStreamProtocol.CHAT, chunk)
                            "responses" -> readOpenAIModelStream(source, OpenAIStreamProtocol.RESPONSES, chunk)
                            null -> readOpenAIModelStream(source, OpenAIStreamProtocol.AUTO, chunk)
                            else -> error("Unknown model protocol: $protocol")
                        }
                    }
                    finishStream(onDone, result)
                } catch (error: Exception) {
                    finishError(onDone, "ERROR: ${error.message ?: "Stream error"}",
                        metadata = (error as? ModelStreamError)?.metadata?.toString())
                } finally {
                    currentStreamCall.compareAndSet(call, null)
                }
            }
        })
        return StreamHandle(call)
    }

    private fun headerList(headers: Map<String, String>?) =
        Headers.Builder().apply {
            headers?.forEach { (name, value) -> add(name, value) }
        }.build()

    private fun deliver(call: Call, callback: LuaFunction) {
        calls.readBody(call) { result ->
            activity.runOnUiThread {
                runCatching {
                    result.fold(
                        onSuccess = { (code, text) -> callback.call(LuaValue.valueOf(code), LuaString.valueOf(text)) },
                        onFailure = { callback.call(LuaString.valueOf("ERROR: ${it.message ?: "Network error"}")) },
                    )
                }.onFailure { activity.sendMsg("AI network callback: ${it.message}") }
            }
        }
    }

    private fun request(url: String, body: String, headers: Map<String, String>?): Request =
        Request.Builder()
            .url(url)
            .post(body.toRequestBody("application/json; charset=utf-8".toMediaTypeOrNull()))
            .headers(headerList(headers))
            .build()

    private fun finishError(onDone: LuaFunction, text: String, detail: String? = null, metadata: String? = null) {
        activity.runOnUiThread {
            runCatching {
                val message = LuaString.valueOf(text)
                val payload = detail?.let(LuaString::valueOf) ?: NIL
                if (metadata == null) onDone.call(message, payload, TRUE)
                else onDone.invoke(LuaValue.varargsOf(arrayOf(message, payload, TRUE, NIL, NIL, NIL, LuaString.valueOf(metadata))))
            }.onFailure { activity.sendMsg("AI stream callback: ${it.message}") }
        }
    }

    private fun deliverChunk(onChunk: LuaFunction, text: String) {
        if (text.isNotEmpty()) activity.runOnUiThread { runCatching { onChunk.call(LuaString.valueOf(text)) } }
    }

    private fun finishStream(onDone: LuaFunction, result: NativeModelResponse) {
        activity.runOnUiThread {
            runCatching {
                onDone.invoke(LuaValue.varargsOf(arrayOf(
                    LuaString.valueOf(result.text),
                    if (result.toolCalls.length() > 0) LuaString.valueOf(result.toolCalls.toString()) else NIL,
                    FALSE,
                    if (result.incomplete) TRUE else FALSE,
                    result.replayOutput?.let { LuaString.valueOf(it.toString()) } ?: NIL,
                    result.reasoning?.takeIf { it.isNotEmpty() }?.let(LuaString::valueOf) ?: NIL,
                    result.usage?.toString()?.let(LuaString::valueOf) ?: NIL,
                )))
            }.onFailure { activity.sendMsg("AI stream callback: ${it.message}") }
        }
    }
}
