package com.nekolaska.ai

import okio.BufferedSource
import org.json.JSONArray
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
)

/** Native gateways can return standard SSE or a complete JSON response. */
internal fun readNativeModelStream(source: BufferedSource, state: NativeModelStream): NativeModelResponse {
    var line = source.readUtf8Line()?.removePrefix("\uFEFF")
    while (line != null && line.isBlank()) line = source.readUtf8Line()
    val first = line?.trimStart()?.firstOrNull()
    if (first == '{') {
        state.accept(JSONObject(line + "\n" + source.readUtf8()))
        return state.finish()
    }
    if (first == '[') {
        // Some Gemini-compatible relays ignore alt=sse and return JSON chunks.
        val events = JSONArray(line + "\n" + source.readUtf8())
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
        val event = JSONObject(payload)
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
