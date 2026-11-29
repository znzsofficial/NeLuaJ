package com.nekolaska.ai

import org.json.JSONArray
import org.json.JSONObject

internal class AnthropicStreamState(private val onText: (String) -> Unit) : NativeModelStream {
    private class ContentBlock(private val source: JSONObject, var closed: Boolean) {
        val type = source.string("type")
        private val fragments = mutableMapOf<String, StringBuilder>()
        private val inputFragments = StringBuilder()
        private val citations = mutableListOf<JSONObject>()
        private var valid = true

        fun string(field: String): String? = fragments[field]?.toString() ?: source.string(field)

        fun arguments(input: JSONObject): String = if (inputFragments.isEmpty()) input.toString() else inputFragments.toString()

        fun append(delta: JSONObject): String? {
            val deltaType = delta.string("type")
            val field = when {
                type == "text" && deltaType == "text_delta" -> "text"
                type == "thinking" && deltaType == "thinking_delta" -> "thinking"
                type == "thinking" && deltaType == "signature_delta" -> "signature"
                type == "tool_use" && deltaType == "input_json_delta" -> "partial_json"
                else -> null
            }
            if (type == "text" && deltaType == "citations_delta") {
                val citation = delta.optJSONObject("citation")
                if (citation == null) valid = false else citations += citation
                return null
            }
            val value = field?.let { delta.string(it) }
            if (field == null || value == null) {
                valid = false
                return null
            }
            if (field == "partial_json") {
                inputFragments.append(value)
            } else {
                fragments.getOrPut(field) { StringBuilder(source.string(field).orEmpty()) }.append(value)
            }
            return value.takeIf { field == "text" }
        }

        fun complete(): JSONObject? {
            if (!closed || !valid) return null
            val block = JSONObject()
            for (key in source.keys()) block.put(key, source.get(key))
            for ((field, value) in fragments) block.put(field, value.toString())
            when (type) {
                "text" -> {
                    if (block.string("text") == null) return null
                    if (citations.isNotEmpty()) {
                        val existing = block.optJSONArray("citations")
                        val combined = JSONArray()
                        if (existing != null) {
                            for (index in 0 until existing.length()) combined.put(existing.get(index))
                        }
                        citations.forEach { combined.put(it) }
                        block.put("citations", combined)
                    }
                }
                "thinking" -> if (block.string("thinking") == null || block.string("signature").isNullOrBlank()) return null
                "redacted_thinking" -> if (block.string("data").isNullOrBlank()) return null
                "tool_use" -> {
                    if (block.string("id")?.matches(toolId) != true || block.string("name").isNullOrBlank()) return null
                    val initial = block.optJSONObject("input") ?: return null
                    val input = if (inputFragments.isEmpty()) initial else parseToolInput(inputFragments.toString()) ?: return null
                    block.put("input", input)
                }
                else -> return null
            }
            return block
        }
    }

    private val blocks = sortedMapOf<Int, ContentBlock>()
    private var started = false
    private var sawMessageDelta = false
    private var stopped = false
    private var stopReason: String? = null
    private val usage = JSONObject()

    override val terminal: Boolean get() = stopped

    override fun accept(event: JSONObject) {
        val type = event.string("type")
        if (type == "error" || !event.isNull("error")) {
            val message = event.optJSONObject("error")?.string("message") ?: event.string("error")
            throw ModelStreamError(message ?: "Anthropic returned an error", event)
        }
        when (type) {
            "message_start" -> {
                startMessage()
                event.optJSONObject("message")?.let { message ->
                    check(message.isNull("role") || message.string("role") == "assistant") { "Invalid Anthropic message role" }
                    recordUsage(message, includeOutput = false)
                    if (!message.isNull("content")) {
                        val content = message.optJSONArray("content") ?: error("Invalid Anthropic message content")
                        addCompleteBlocks(content)
                    }
                }
            }
            "content_block_start" -> {
                checkBlockPhase()
                val index = indexOf(event)
                check(index !in blocks) { "Duplicate Anthropic content block index" }
                val block = event.optJSONObject("content_block") ?: error("Missing Anthropic content block")
                addBlock(index, block, closed = false)
            }
            "content_block_delta" -> {
                val block = openBlock(event)
                val delta = event.optJSONObject("delta") ?: error("Missing Anthropic content delta")
                block.append(delta)?.takeIf(String::isNotEmpty)?.let(onText)
            }
            "content_block_stop" -> openBlock(event).closed = true
            "message_delta" -> {
                checkStreaming()
                sawMessageDelta = true
                val delta = event.optJSONObject("delta") ?: error("Missing Anthropic message delta")
                recordUsage(event)
                delta.string("stop_reason")?.let { reason ->
                    check(stopReason == null || stopReason == reason) { "Conflicting Anthropic stop reasons" }
                    stopReason = reason
                }
            }
            "message_stop" -> {
                checkStreaming()
                stopped = true
            }
            "message" -> {
                startMessage()
                check(event.string("role") == "assistant") { "Invalid Anthropic message role" }
                val content = event.optJSONArray("content") ?: error("Missing Anthropic message content")
                addCompleteBlocks(content)
                recordUsage(event)
                stopReason = event.string("stop_reason")
                stopped = true
            }
            // Ping and future event types do not change the message state.
        }
    }

    override fun finish(): NativeModelResponse {
        val text = textOf("text", "text")
        val reasoning = textOf("thinking", "thinking").ifEmpty { null }
        val reportedUsage = usage.takeIf { it.length() > 0 }
        fun incomplete() = NativeModelResponse(text, incomplete = true, reasoning = reasoning, usage = reportedUsage)

        if (!stopped || stopReason !in completeReasons) return incomplete()
        val replay = JSONArray()
        val calls = JSONArray()
        val seenIds = mutableSetOf<String>()
        for ((index, part) in blocks) {
            if (index != replay.length()) return incomplete()
            val block = part.complete() ?: return incomplete()
            if (part.type == "tool_use") {
                val id = block.getString("id")
                if (stopReason != "tool_use" || !seenIds.add(id)) return incomplete()
                calls.put(JSONObject()
                    .put("id", id)
                    .put("name", block.getString("name"))
                    .put("arguments", part.arguments(block.getJSONObject("input"))))
            }
            replay.put(block)
        }
        if (stopReason == "tool_use" && calls.length() == 0) return incomplete()
        return NativeModelResponse(text, calls, replay.takeIf { it.length() > 0 }, reasoning = reasoning, usage = reportedUsage)
    }

    private fun recordUsage(packet: JSONObject, includeOutput: Boolean = true) {
        val counts = packet.optJSONObject("usage") ?: return
        for (field in usageFields) {
            if (!includeOutput && field == "output_tokens") continue
            val count = counts.opt(field) as? Number ?: continue
            if (count.toDouble().isFinite()) usage.put(field, count)
        }
    }

    private fun startMessage() {
        check(!started) { "Unexpected second Anthropic message" }
        started = true
    }

    private fun checkStreaming() {
        check(started && !stopped) { "Unexpected Anthropic message event" }
    }

    private fun checkBlockPhase() {
        checkStreaming()
        check(!sawMessageDelta) { "Anthropic content block after message delta" }
    }

    private fun openBlock(event: JSONObject): ContentBlock {
        checkBlockPhase()
        return blocks[indexOf(event)]?.takeUnless { it.closed }
            ?: error("Anthropic content block is not open")
    }

    private fun addCompleteBlocks(content: JSONArray) {
        for (index in 0 until content.length()) {
            val block = content.optJSONObject(index) ?: error("Invalid Anthropic content block")
            addBlock(index, block, closed = true)
        }
    }

    private fun addBlock(index: Int, source: JSONObject, closed: Boolean) {
        val block = ContentBlock(source, closed)
        blocks[index] = block
        if (block.type == "text") block.string("text")?.takeIf(String::isNotEmpty)?.let(onText)
    }

    private fun textOf(type: String, field: String): String = buildString {
        for (block in blocks.values) if (block.type == type) append(block.string(field).orEmpty())
    }

    companion object {
        private val completeReasons = setOf("end_turn", "stop_sequence", "tool_use", "refusal")
        private val toolId = Regex("[A-Za-z0-9_-]+")
        private val usageFields = listOf("input_tokens", "output_tokens", "cache_creation_input_tokens", "cache_read_input_tokens")

        private fun JSONObject.string(field: String): String? = opt(field) as? String

        private fun indexOf(event: JSONObject): Int = (event.opt("index") as? Number)
            ?.toString()?.toIntOrNull()?.takeIf { it >= 0 } ?: error("Invalid Anthropic content block index")
    }
}
