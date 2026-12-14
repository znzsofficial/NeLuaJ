package com.nekolaska.ai

import okio.BufferedSource
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

internal enum class OpenAIStreamProtocol { CHAT, RESPONSES, AUTO }

internal fun readOpenAIModelStream(
    source: BufferedSource,
    protocol: OpenAIStreamProtocol,
    onText: (String) -> Unit,
): NativeModelResponse {
    val state = OpenAIStreamState(protocol, onText)
    var line = source.readUtf8Line()?.removePrefix("\uFEFF")
    while (line != null && line.isBlank()) line = source.readUtf8Line()
    if (line?.trimStart()?.startsWith('{') == true) {
        val document = jsonObject(line + "\n" + source.readUtf8()) ?: error("Invalid OpenAI response JSON")
        state.accept(document, document = true)
        return state.finish()
    }

    var eventName = ""
    val pending = StringBuilder()
    var brokenFrame = false
    while (line != null) {
        val field = line.trimStart()
        when {
            field.isEmpty() -> {
                if (pending.isNotEmpty()) brokenFrame = true
                pending.setLength(0)
                eventName = ""
            }
            field.startsWith("event:") -> {
                if (pending.isNotEmpty()) brokenFrame = true
                pending.setLength(0)
                eventName = field.substring(6).trim()
            }
            field.startsWith("data:") -> {
                val data = field.substring(5).removePrefix(" ")
                if (data.trim() == "[DONE]") {
                    if (pending.isNotEmpty()) brokenFrame = true
                    state.doneSentinel()
                    break
                }
                // Many compatible relays omit blank separators. A full JSON
                // data line is still a packet; otherwise join SSE data lines.
                if (pending.isNotEmpty() || data.trimStart().startsWith('{')) {
                    if (pending.isNotEmpty()) pending.append('\n')
                    pending.append(data)
                    if (data.trimEnd().endsWith('}')) {
                        val event = jsonObject(pending.toString()) ?: jsonObject(data)?.also { brokenFrame = true }
                        if (event != null) {
                            pending.setLength(0)
                            state.accept(event, eventName)
                            eventName = ""
                            if (state.terminal) break
                        }
                    }
                }
            }
        }
        line = source.readUtf8Line()
    }
    val result = state.finish()
    if (!brokenFrame && pending.isEmpty()) return result
    // Missing deltas can leave syntactically valid but incomplete tool arguments.
    return NativeModelResponse(result.text, incomplete = true, reasoning = result.reasoning, usage = result.usage)
}

private fun jsonObject(raw: String): JSONObject? {
    val text = raw.trim()
    if (!text.startsWith('{') || !text.endsWith('}')) return null
    return try {
        val parser = JSONTokener(text)
        val value = parser.nextValue()
        if (value is JSONObject && parser.nextClean() == '\u0000') {
            check(isStrictModelJson(text, objectOnly = true)) { "Invalid OpenAI response JSON" }
            value
        } else null
    } catch (_: JSONException) {
        null
    }
}

private fun JSONObject.string(key: String): String? = opt(key) as? String

private class OpenAIStreamState(protocol: OpenAIStreamProtocol, private val onText: (String) -> Unit) {
    private data class ChatCall(
        var id: String = "",
        var name: String = "",
        var arguments: String? = null,
        var legacy: Boolean = false,
    )

    private val text = StringBuilder()
    private val reasoning = StringBuilder()
    private val chatCalls = sortedMapOf<Int, ChatCall>()
    private val responses = ResponsesStreamState()
    private val observedResponseCalls = mutableSetOf<String>()
    private val closedResponseCalls = mutableSetOf<String>()
    private var authoritativeOutput: JSONArray? = null
    private var selected = protocol.takeUnless { it == OpenAIStreamProtocol.AUTO }
    private var sawChatChoice = false
    private var chatFinishReason: String? = null
    private var usage: JSONObject? = null
    private var incomplete = false
    var terminal = false
        private set

    private fun appendText(part: String?) {
        if (part.isNullOrEmpty()) return
        text.append(part)
        onText(part)
    }

    private fun replaceText(snapshot: String) {
        if (snapshot.startsWith(text)) appendText(snapshot.substring(text.length))
        else if (snapshot.isNotEmpty()) {
            text.setLength(0)
            text.append(snapshot)
        }
    }

    fun doneSentinel() {
        // [DONE] alone is not a Responses completion event.
        if (selected == OpenAIStreamProtocol.CHAT && sawChatChoice) terminal = true
    }

    fun accept(json: JSONObject, eventName: String = "", document: Boolean = false) {
        val event = json.string("type") ?: json.string("event") ?: eventName
        if (eventName == "error" || event == "error" || !json.isNull("error")) fail(json)
        val objectType = json.string("object")
        val responseDocument = objectType == "response" ||
            (document && json.optJSONArray("output") != null && json.string("status") != null)
        val choices = json.optJSONArray("choices")
        val packet = when {
            event.startsWith("response.") || responseDocument -> OpenAIStreamProtocol.RESPONSES
            choices != null && (choices.length() > 0 ||
                (selected == OpenAIStreamProtocol.CHAT && json.optJSONObject("usage") != null)) -> OpenAIStreamProtocol.CHAT
            else -> return
        }
        // Legacy autodetection locks to the first data-bearing wire format;
        // an explicitly selected protocol never consumes other packets.
        if (selected == null) selected = packet
        if (selected != packet) return
        if (packet == OpenAIStreamProtocol.RESPONSES) {
            if (responseDocument) finishResponses(json, json.string("status")) else acceptResponseEvent(json, event)
        } else {
            acceptChat(json, document)
        }
    }

    private fun fail(json: JSONObject): Nothing {
        val error = json.optJSONObject("error")
        val message = error?.string("message") ?: json.string("error") ?: json.string("message")
        throw ModelStreamError(message ?: "OpenAI stream request failed", json)
    }

    private fun JSONObject.hasTools() = has("tool_calls") || has("tool_call") || has("function_call") ||
        has("name") || has("arguments")

    private fun JSONObject.arguments(): String? {
        val value = opt("arguments")
        if (value == null || value === JSONObject.NULL) return null
        if (value is String) return value
        if (value is JSONObject) return value.toString()
        incomplete = true
        return null
    }

    private fun acceptChat(packet: JSONObject, document: Boolean) {
        packet.optJSONObject("usage")?.let { usage = it }
        val choice = packet.optJSONArray("choices")?.optJSONObject(0) ?: return
        sawChatChoice = true
        val delta = choice.optJSONObject("delta")?.takeUnless { it.length() == 0 }
        val message = choice.optJSONObject("message")
        val payload = when {
            choice.hasTools() -> choice
            delta?.hasTools() == true -> delta
            message?.hasTools() == true -> message
            else -> delta ?: message
        }
        val snapshot = payload != null && payload === message
        if (payload !== delta) appendText(delta?.string("content"))
        if (payload != null) {
            val content = payload.string("content") ?: payload.string("refusal") ?:
                message?.string("content")?.takeIf { payload === choice && delta == null }
            if (snapshot && content != null) replaceText(content) else appendText(content)
            val thought = payload.string("reasoning_content") ?: payload.string("reasoning")
            if (!thought.isNullOrEmpty()) {
                if (snapshot) reasoning.setLength(0)
                reasoning.append(thought)
            }
            if (payload.has("name") || payload.has("arguments")) chatCall(0, payload, snapshot)
            payload.optJSONArray("tool_calls")?.let { tools ->
                for (index in 0 until tools.length()) {
                    val tool = tools.optJSONObject(index)
                    if (tool == null) incomplete = true
                    else chatCall(tool.optInt("index", index), tool, snapshot)
                }
            }
            payload.optJSONObject("tool_call")?.let { chatCall(it.optInt("index", 0), it, snapshot) }
            payload.optJSONObject("function_call")?.let { chatCall(0, it, snapshot, legacy = true) }
        }

        val reason = (choice.string("finish_reason") ?: packet.string("finish_reason"))
            ?.trim()?.lowercase()?.takeUnless { it.isEmpty() || it == "null" }
        val objectType = packet.string("object")
        val fullMessage = message != null && delta == null &&
            (objectType == "chat.completion" || (document && objectType.isNullOrEmpty()))
        if (reason != null || fullMessage) {
            chatFinishReason = reason
            terminal = true
            if (reason in truncatedChatReasons) incomplete = true
        }
    }

    private fun chatCall(index: Int, source: JSONObject, snapshot: Boolean, legacy: Boolean = false) {
        val call = chatCalls.getOrPut(index) { ChatCall() }
        val function = source.optJSONObject("function") ?: source
        source.string("id")?.takeIf { it.isNotEmpty() }?.let { call.id = it }
        (function.string("name") ?: source.string("name"))?.takeIf { it.isNotEmpty() }?.let { call.name = it }
        val argument = function.arguments() ?: source.arguments()
        if (argument != null) {
            val full = snapshot || function.opt("arguments") is JSONObject || source.opt("arguments") is JSONObject
            if (!full || argument.isNotEmpty() || call.arguments == null) {
                call.arguments = if (full) argument else call.arguments.orEmpty() + argument
            }
        }
        call.legacy = call.legacy || legacy
    }

    private fun acceptResponseEvent(json: JSONObject, event: String) {
        val response = json.optJSONObject("response") ?: json
        when (event) {
            "response.failed" -> fail(response)
            "response.completed" -> {
                val status = response.string("status") ?: "completed"
                finishResponses(response, status)
                if (!terminal) {
                    // The terminal event and payload disagree. Do not wait
                    // for another event or dispatch from the invalid result.
                    terminal = true
                    incomplete = true
                }
            }
            "response.done" -> finishResponses(response, response.string("status"))
            "response.incomplete", "response.cancelled", "response.canceled" -> finishResponses(response, "incomplete")
            "response.output_text.delta", "response.refusal.delta" -> appendText(json.string("delta"))
            "response.reasoning_text.delta", "response.reasoning_summary_text.delta" ->
                json.string("delta")?.let(reasoning::append)
            "response.output_item.added", "response.output_item.done" -> {
                val item = json.optJSONObject("item") ?: return
                val index = (json.opt("output_index") as? Number)?.toInt()
                val itemId = item.string("id").orEmpty()
                responses.recordOutput(index, itemId, item.toString())
                if (item.string("type") == "function_call") {
                    val id = item.string("call_id").orEmpty()
                    observeCall(id, itemId, event == "response.output_item.done" && item.hasCompleteStatus())
                    responses.observeFunctionCall(id, itemId, index, item.string("name"), item.arguments())
                }
            }
            "response.function_call_arguments.delta", "response.function_call_arguments.done" -> {
                val id = json.string("call_id").orEmpty()
                val itemId = json.string("item_id").orEmpty()
                val index = (json.opt("output_index") as? Number)?.toInt()
                val isDone = event.endsWith(".done")
                val arg = if (isDone) json.arguments() else json.string("delta")
                observeCall(id, itemId, isDone && arg != null)
                if (isDone) responses.setArguments(id, itemId, index, arg)
                else if (arg != null) responses.appendArguments(id, itemId, index, arg)
            }
        }
    }

    private fun observeCall(id: String, itemId: String, closed: Boolean) {
        for (ref in listOf(id, itemId)) {
            if (ref.isEmpty()) continue
            observedResponseCalls += ref
            if (closed) closedResponseCalls += ref
        }
    }

    private fun JSONObject.hasCompleteStatus() = string("status")?.let { it == "completed" } ?: true

    private fun finishResponses(response: JSONObject, status: String?) {
        if (status == "failed" || !response.isNull("error")) fail(response)
        response.optJSONObject("usage")?.let { usage = it }
        authoritativeOutput = response.optJSONArray("output")
        authoritativeOutput?.let { replaceText(responseText(it)) }
        if (status == null || status == "queued" || status == "in_progress") return
        terminal = true
        if (status != "completed") incomplete = true
    }

    private fun responseText(output: JSONArray) = buildString {
        for (i in 0 until output.length()) {
            val item = output.optJSONObject(i) ?: continue
            if (item.string("type") != "message") continue
            val content = item.optJSONArray("content") ?: continue
            for (j in 0 until content.length()) {
                val part = content.optJSONObject(j) ?: continue
                when (part.string("type")) {
                    "output_text" -> append(part.string("text").orEmpty())
                    "refusal" -> append(part.string("refusal").orEmpty())
                }
            }
        }
    }

    fun finish(): NativeModelResponse {
        if (selected == OpenAIStreamProtocol.RESPONSES && text.isEmpty() && authoritativeOutput == null) {
            // Some relays send message snapshots without text deltas.
            appendText(responseText(JSONArray(responses.responseOutput().map(::JSONObject))))
        }
        fun partial() = NativeModelResponse(text.toString(), incomplete = true, reasoning = reasoning.toString(), usage = usage)
        if (!terminal || incomplete) return partial()
        val calls = JSONArray()
        val ids = mutableSetOf<String>()
        fun addCall(id: String, name: String, args: String, itemId: String? = null, legacy: Boolean = false): Boolean {
            if (id.isBlank() || name.isBlank() || parseToolInput(args) == null || !ids.add(id)) return false
            calls.put(JSONObject().put("id", id).put("name", name).put("arguments", args).apply {
                itemId?.let { put("item_id", it) }
                if (legacy) put("legacy_function_call", true)
                if (calls.length() == 0 && reasoning.isNotEmpty()) put("reasoning_content", reasoning.toString())
            })
            return true
        }

        var output: JSONArray? = null
        if (selected == OpenAIStreamProtocol.CHAT) {
            for ((index, call) in chatCalls) {
                val args = call.arguments ?: return partial()
                if (!addCall(call.id.ifBlank { "call_$index" }, call.name.trim(), args, legacy = call.legacy)) return partial()
            }
            if (calls.length() == 0 && chatFinishReason in setOf("tool_calls", "function_call")) return partial()
        } else if (selected == OpenAIStreamProtocol.RESPONSES) {
            output = authoritativeOutput
            if (output != null) {
                for (i in 0 until output.length()) {
                    val item = output.optJSONObject(i) ?: return partial()
                    if (item.string("type") != "function_call") continue
                    if (!item.hasCompleteStatus() ||
                        !addCall(item.string("call_id").orEmpty(), item.string("name").orEmpty(),
                            item.arguments().orEmpty(), item.string("id"))) return partial()
                }
            } else {
                val resolved = mutableSetOf<String>()
                val items = responses.responseOutput().map(::JSONObject)
                val byId = responses.toolCalls().associateBy { it.id }
                for (item in items) {
                    if (item.string("type") != "function_call") continue
                    val callId = item.string("call_id") ?: return partial()
                    val call = byId[callId] ?: return partial()
                    if ((call.id !in closedResponseCalls && call.itemId?.let(closedResponseCalls::contains) != true) ||
                        !item.hasCompleteStatus() || !addCall(call.id, call.name, call.arguments, call.itemId)) return partial()
                    resolved += call.id
                    call.itemId?.let(resolved::add)
                    item.put("arguments", call.arguments)
                }
                if (!resolved.containsAll(observedResponseCalls)) return partial()
                output = JSONArray(items)
            }
        }
        return NativeModelResponse(text.toString(), calls, output?.takeIf { it.length() > 0 },
            reasoning = reasoning.toString(), usage = usage)
    }

    companion object {
        private val truncatedChatReasons = setOf("length", "content_filter", "max_tokens", "incomplete", "cancelled", "canceled", "error")
    }
}
