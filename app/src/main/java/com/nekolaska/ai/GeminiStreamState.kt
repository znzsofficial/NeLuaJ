package com.nekolaska.ai

import org.json.JSONArray
import org.json.JSONObject

/** Collects GenerateContent parts in wire order and releases calls only after STOP. */
internal class GeminiStreamState(private val onText: (String) -> Unit) : NativeModelStream {
    private val text = StringBuilder()
    private val reasoning = StringBuilder()
    private val replay = JSONArray()
    private val calls = JSONArray()
    private val callIds = mutableSetOf<String>()
    private var candidateIndex: Int? = null
    private var finishReason: String? = null
    private var invalidOutput = false
    private var pendingCall: PartialCall? = null
    private val usage = JSONObject()

    override val terminal: Boolean
        get() = finishReason in supportedFinishReasons

    override fun accept(event: JSONObject) {
        if ((event.has("error") && !event.isNull("error")) || event.opt("type") == "error") {
            val detail = event.optJSONObject("error")?.optString("message")
                ?: (event.opt("error") as? String) ?: event.optString("message")
            throw ModelStreamError(detail.ifBlank { "Gemini returned an error" }, event)
        }
        val feedback = event.optJSONObject("promptFeedback")
        val blocked = feedback?.optString("blockReason").orEmpty()
        if (blocked.isNotEmpty() && blocked != "BLOCK_REASON_UNSPECIFIED") {
            throw IllegalStateException("Gemini blocked the prompt: $blocked")
        }
        val counts = event.optJSONObject("usageMetadata")
        if (counts != null) {
            for (field in counts.keys()) {
                val count = counts.opt(field) as? Number ?: continue
                if (count.toDouble().isFinite()) usage.put(field, count)
            }
        }
        if (event.isNull("candidates")) {
            check(feedback != null || counts != null ||
                event.opt("modelVersion") is String || event.opt("responseId") is String) {
                "Expected a Gemini GenerateContent response"
            }
            return
        }
        val candidates = checkNotNull(event.optJSONArray("candidates")) { "Invalid Gemini candidates" }
        val candidate = selectCandidate(candidates) ?: return
        val content = candidate.optJSONObject("content")
        check(candidate.isNull("content") || content != null) { "Invalid Gemini candidate content" }
        check(content == null || content.isNull("role") || content.opt("role") == "model") {
            "Invalid Gemini model role"
        }
        val parts = content?.optJSONArray("parts")
        check(content == null || content.isNull("parts") || parts != null) { "Invalid Gemini parts" }
        val reason = candidate.opt("finishReason")
        check(candidate.isNull("finishReason") || reason is String) { "Invalid Gemini finish reason" }
        val terminal = (reason as? String)?.takeUnless { it.isEmpty() || it == "FINISH_REASON_UNSPECIFIED" }
        if (finishReason != null) {
            if ((parts != null && parts.length() > 0) || (terminal != null && terminal != finishReason)) {
                invalidOutput = true
            }
            return
        }
        if (parts != null) {
            for (index in 0 until parts.length()) {
                val part = parts.optJSONObject(index)
                if (part == null) invalidOutput = true else acceptPart(part)
            }
        }
        finishReason = terminal
        if (terminal != null && terminal !in supportedFinishReasons) {
            val detail = candidate.optString("finishMessage")
            throw IllegalStateException("Gemini finished with $terminal" + if (detail.isBlank()) "" else ": $detail")
        }
    }

    private fun selectCandidate(candidates: JSONArray): JSONObject? {
        if (candidates.length() == 0) return null
        val first = checkNotNull(candidates.optJSONObject(0)) { "Invalid Gemini candidate" }
        val firstIndex = checkNotNull(indexOf(first)) { "Invalid Gemini candidate index" }
        val selected = candidateIndex
        if (selected == null) {
            candidateIndex = firstIndex
            return first
        }
        if (selected == firstIndex) return first
        for (position in 1 until candidates.length()) {
            val candidate = candidates.optJSONObject(position) ?: continue
            if (indexOf(candidate) == selected) return candidate
        }
        return null
    }

    private fun indexOf(candidate: JSONObject): Int? {
        if (candidate.isNull("index")) return 0
        val value = candidate.opt("index") as? Number ?: return null
        val index = value.toInt()
        return index.takeIf { it >= 0 && it.toDouble() == value.toDouble() }
    }

    private fun acceptPart(part: JSONObject) {
        if ((part.has("thought") && part.opt("thought") !is Boolean) ||
            (part.has("thoughtSignature") && part.opt("thoughtSignature") !is String)) {
            invalidOutput = true
            return
        }
        if (part.has("functionCall")) {
            if (!acceptCall(part)) invalidOutput = true
            return
        }
        if (pendingCall != null) invalidOutput = true
        val segment = part.opt("text")
        if (part.has("text") && segment !is String) {
            invalidOutput = true
            return
        }
        replay.put(part)
        if (segment is String && segment.isNotEmpty()) {
            if (part.opt("thought") == true) {
                reasoning.append(segment)
            } else {
                text.append(segment)
                onText(segment)
            }
        }
    }

    private fun acceptCall(part: JSONObject): Boolean {
        val fragment = part.optJSONObject("functionCall") ?: return false
        if (!part.hasOnly(callPartFields) || !fragment.hasOnly(fragmentFields)) return false
        val name = fragment.opt("name")
        if (fragment.has("name") && (name !is String || !functionName.matches(name))) return false
        val id = fragment.opt("id")
        if (fragment.has("id") && id !is String) return false
        val args = fragment.optJSONObject("args")
        val partial = fragment.optJSONArray("partialArgs")
        val continued = fragment.opt("willContinue")
        if ((fragment.has("args") && args == null) || (fragment.has("partialArgs") && partial == null) ||
            (fragment.has("willContinue") && continued !is Boolean)) return false

        val pending = pendingCall
        if (pending == null && partial == null && continued != true) {
            if (name !is String) return false
            val replayPart = if (fragment.has("willContinue")) {
                JSONObject(part.toString()).apply { getJSONObject("functionCall").remove("willContinue") }
            } else part
            return completeCall(replayPart, name, id as? String, args)
        }

        // The Developer API sends complete args. Some gateways expose the optional Vertex
        // partialArgs format: one contiguous, explicitly continued call at a time.
        if (args != null) return false
        val call = pending ?: PartialCall(part, name as? String ?: return false, id as? String)
        if (pending != null) {
            val incomingId = (id as? String)?.takeIf { it.isNotEmpty() }
            if (incomingId != null && incomingId != call.id) return false
            if (name != null && (incomingId == null || name != call.name)) return false
            if (part.has("thoughtSignature") || part.has("thought")) return false
        }
        if (partial != null) {
            for (index in 0 until partial.length()) {
                val argument = partial.optJSONObject(index) ?: return false
                if (!call.arguments.accept(argument)) return false
            }
        }
        pendingCall = if (continued == true) call else null
        if (pendingCall != null) return true
        val assembled = call.arguments.complete() ?: return false
        val replayPart = JSONObject(call.firstPart.toString()).put("functionCall", JSONObject().apply {
            put("name", call.name)
            if (call.id != null) put("id", call.id)
            put("args", assembled)
        })
        return completeCall(replayPart, call.name, call.id, assembled)
    }

    private fun completeCall(part: JSONObject, name: String, wireId: String?, args: JSONObject?): Boolean {
        val id = wireId?.takeIf { it.isNotEmpty() } ?: "gemini_call_${calls.length() + 1}"
        if (!callIds.add(id)) return false
        calls.put(JSONObject().put("id", id).put("name", name).put("arguments", args?.toString() ?: "{}"))
        replay.put(part)
        return true
    }

    override fun finish(): NativeModelResponse {
        val incomplete = finishReason != "STOP" || invalidOutput || pendingCall != null
        return NativeModelResponse(
            text = text.toString(),
            toolCalls = if (incomplete) JSONArray() else calls,
            replayOutput = replay.takeIf { !incomplete && it.length() > 0 },
            incomplete = incomplete,
            reasoning = reasoning.toString().ifEmpty { null },
            usage = usage.takeIf { it.length() > 0 },
        )
    }

    private class PartialCall(val firstPart: JSONObject, val name: String, val id: String?) {
        val arguments = PartialArguments()
    }

    private class PartialArguments {
        private val args = JSONObject()
        private val openStrings = mutableMapOf<String, StringBuilder>()

        fun accept(fragment: JSONObject): Boolean {
            val path = fragment.opt("jsonPath") as? String ?: return false
            if (!path.startsWith("$.") || !argumentPath.matches(path)) return false
            val keptOpen = fragment.opt("willContinue")
            if (fragment.has("willContinue") && keptOpen !is Boolean) return false
            val fields = argumentValues.filter(fragment::has)
            if (fields.size > 1) return false
            val value = when (fields.singleOrNull()) {
                "stringValue" -> fragment.opt("stringValue") as? String ?: return false
                "numberValue" -> (fragment.opt("numberValue") as? Number)
                    ?.takeIf { it.toDouble().isFinite() } ?: return false
                "boolValue" -> fragment.opt("boolValue") as? Boolean ?: return false
                "nullValue" -> if (fragment.opt("nullValue") === JSONObject.NULL) JSONObject.NULL else return false
                else -> null
            }
            val open = openStrings[path]
            if (open != null) {
                if (value != null && value !is String) return false
                if (value is String) open.append(value)
                if (keptOpen == true) return value is String
                openStrings.remove(path)
                return set(path, open.toString())
            }
            if (keptOpen == true) {
                if (value !is String) return false
                openStrings[path] = StringBuilder(value)
                return true
            }
            return value != null && set(path, value)
        }

        fun complete(): JSONObject? = args.takeIf { openStrings.isEmpty() }

        // Only unambiguous object keys and contiguous nonnegative array indices are accepted.
        private fun set(path: String, value: Any): Boolean {
            val segments = argumentSegment.findAll(path).toList()
            var container: Any = args
            for ((position, segment) in segments.withIndex()) {
                val last = position == segments.lastIndex
                val child = when {
                    last -> value
                    segments[position + 1].groups[1] != null -> JSONObject()
                    else -> JSONArray()
                }
                container = when (val target = container) {
                    is JSONObject -> {
                        val key = segment.groups[1]?.value ?: return false
                        val existing = target.opt(key)
                        if (last && existing != null) return false
                        if (existing == null) target.put(key, child)
                        existing ?: child
                    }
                    is JSONArray -> {
                        val index = segment.groups[2]?.value?.toIntOrNull() ?: return false
                        if (index > target.length()) return false
                        val existing = target.opt(index)
                        if (last && existing != null) return false
                        if (existing == null) target.put(index, child)
                        existing ?: child
                    }
                    else -> return false
                }
            }
            return true
        }
    }

    private companion object {
        val supportedFinishReasons = setOf("STOP", "MAX_TOKENS", "CONTINUATION")
        val functionName = Regex("[A-Za-z0-9_.:-]{1,128}")
        val callPartFields = setOf("functionCall", "thought", "thoughtSignature")
        val fragmentFields = setOf("name", "id", "args", "partialArgs", "willContinue")
        val argumentValues = listOf("stringValue", "numberValue", "boolValue", "nullValue")
        const val argumentSegmentPattern = "\\.([A-Za-z_][A-Za-z0-9_]*)|\\[(0|[1-9][0-9]*)]"
        val argumentPath = Regex("\\$(?:$argumentSegmentPattern){1,64}")
        val argumentSegment = Regex(argumentSegmentPattern)

        fun JSONObject.hasOnly(fields: Set<String>): Boolean = keys().asSequence().all(fields::contains)
    }
}
