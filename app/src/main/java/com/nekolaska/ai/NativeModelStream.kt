package com.nekolaska.ai

import okio.BufferedSource
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal interface NativeModelStream {
    /** The provider ended this response; finish() separately validates it. */
    val terminal: Boolean get() = false
    fun accept(event: JSONObject)
    fun finish(): NativeModelResponse
}

internal data class NativeModelResponse(
    val text: String,
    val toolCalls: JSONArray = JSONArray(),
    val replayOutput: JSONArray? = null,
    val incomplete: Boolean = false,
    val reasoning: String? = null,
    val usage: JSONObject? = null,
)

/** Only provider error fields cross the stream boundary, apart from the existing message. */
internal class ModelStreamError(message: String, packet: JSONObject) : IllegalStateException(message) {
    val metadata: JSONObject? = JSONObject().apply {
        val error = packet.optJSONObject("error") ?: packet
        for (field in listOf("code", "type")) {
            (error.opt(field) as? String)?.let { put(field, it) }
        }
        (error.opt("message") as? String)?.take(2000)?.let { put("message", it) }
    }.takeIf { it.length() > 0 }
}

private val jsonToken = Regex(
    """[ \t\r\n]*("(?:[^"\\\x00-\x1f]|\\(?:["\\/bfnrt]|u[0-9a-fA-F]{4}))*+"|-?(?:0|[1-9][0-9]*)(?:\.[0-9]+)?(?:[eE][+-]?[0-9]+)?|true|false|null|[{}\[\]:,])"""
).toPattern()

internal fun isStrictModelJson(encoded: String, objectOnly: Boolean = false): Boolean {
    // Android's JSONObject accepts non-JSON literals and separators. Check
    // the wire syntax before it can silently repair inline tool arguments.
    val source = encoded.trimEnd(' ', '\t', '\r', '\n')
    val matcher = jsonToken.matcher(source)
    var end = 0
    var token: String? = null
    fun advance() {
        matcher.region(end, source.length)
        token = if (matcher.lookingAt()) {
            end = matcher.end()
            matcher.group(1)
        } else null
    }
    fun consume(value: String): Boolean {
        if (token != value) return false
        advance()
        return true
    }
    fun readValue(depth: Int): Boolean {
        if (depth > 128) return false
        val objectValue = consume("{")
        if (!objectValue && !consume("[")) {
            if (token == null || token == "}" || token == "]" || token == ":" || token == ",") return false
            advance()
            return true
        }
        val closing = if (objectValue) "}" else "]"
        if (consume(closing)) return true
        do {
            if (objectValue) {
                if (token?.startsWith('"') != true) return false
                advance()
                if (!consume(":")) return false
            }
            if (!readValue(depth + 1)) return false
        } while (consume(","))
        return consume(closing)
    }
    advance()
    return (token == "{" || (!objectOnly && token == "[")) && readValue(0) && token == null && end == source.length
}

internal fun parseToolInput(encoded: String): JSONObject? {
    if (!isStrictModelJson(encoded, objectOnly = true)) return null
    return try { JSONObject(encoded) } catch (_: JSONException) { null }
}

private fun checkedJson(encoded: String): String {
    check(isStrictModelJson(encoded)) { "Invalid native model response JSON" }
    return encoded
}

/** Native gateways can return standard SSE or a complete JSON response. */
internal fun readNativeModelStream(source: BufferedSource, state: NativeModelStream): NativeModelResponse {
    var line = source.readUtf8Line()?.removePrefix("\uFEFF")
    while (line != null && line.isBlank()) line = source.readUtf8Line()
    val first = line?.trimStart()?.firstOrNull()
    if (first == '{') {
        state.accept(JSONObject(checkedJson(line + "\n" + source.readUtf8())))
        return state.finish()
    }
    if (first == '[') {
        // Some Gemini-compatible relays ignore alt=sse and return JSON chunks.
        val events = JSONArray(checkedJson(line + "\n" + source.readUtf8()))
        for (index in 0 until events.length()) {
            state.accept(events.getJSONObject(index))
            if (state.terminal) break
        }
        return state.finish()
    }

    val data = mutableListOf<String>()
    var eventName = ""
    fun dispatch(): Boolean {
        if (data.isEmpty()) return false
        val payload = data.joinToString("\n")
        data.clear()
        if (payload.isBlank()) return false
        if (payload.trim() == "[DONE]") return true
        val event = JSONObject(checkedJson(payload))
        if (eventName == "error" && !event.has("type")) event.put("type", "error")
        state.accept(event)
        return state.terminal
    }

    var acceptedFrame = false
    while (line != null) {
        when {
            line.isEmpty() -> {
                if (data.isNotEmpty()) acceptedFrame = true
                if (dispatch()) return state.finish()
                eventName = ""
            }
            line.startsWith("data:") -> data.add(line.removePrefix("data:").removePrefix(" "))
            line.startsWith("event:") -> eventName = line.removePrefix("event:").trim()
        }
        line = source.readUtf8Line()
    }
    if (!acceptedFrame) throw IllegalStateException("Expected model JSON or an SSE event")
    // An unfinished frame at EOF is not a completion marker.
    return state.finish()
}
