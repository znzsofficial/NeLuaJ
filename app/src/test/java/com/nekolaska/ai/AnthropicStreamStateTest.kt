package com.nekolaska.ai

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AnthropicStreamStateTest {
    @Test
    fun textStreamsWithoutWaitingForTheTerminalEvent() {
        val chunks = mutableListOf<String>()
        val state = AnthropicStreamState { chunks += it }
        state.start()
        state.block(0, """{"type":"text","text":"Hello"}""")
        state.event("""{"type":"ping"}""")
        state.event("""{"type":"future_event"}""")
        state.delta(0, "text_delta", "text", ", world!")
        assertEquals(listOf("Hello", ", world!"), chunks)
        state.close(0)
        assertFalse(state.terminal)
        state.stop("end_turn")

        val result = state.finish()
        assertTrue(state.terminal)
        assertFalse(result.incomplete)
        assertEquals("Hello, world!", result.text)
        assertEquals(0, result.toolCalls.length())
        assertEquals(result.text, result.replayOutput!!.getJSONObject(0).getString("text"))
    }

    @Test
    fun batchedCallsAndOpaqueThinkingKeepTheirBlockOrder() {
        val state = AnthropicStreamState {}
        state.start()
        state.block(0, """{"type":"thinking","thinking":"","signature":""}""")
        state.delta(0, "signature_delta", "signature", "opaque-")
        state.delta(0, "signature_delta", "signature", "signature")
        state.close(0)
        state.block(1, """{"type":"redacted_thinking","data":"unmodified-data"}""")
        state.close(1)
        state.block(2, """{"type":"text","text":"Reading the files."}""")
        state.close(2)
        state.block(4, """{"type":"tool_use","id":"toolu_b","name":"list_files","input":{}}""")
        state.block(3, """{"type":"tool_use","id":"toolu_a","name":"read_file","input":{}}""")
        state.delta(3, "input_json_delta", "partial_json", "")
        state.delta(3, "input_json_delta", "partial_json", """{"paths":["one""")
        state.close(4)
        state.delta(3, "input_json_delta", "partial_json", """.lua"],"recursive":false}""")
        state.close(3)
        state.stop("tool_use")

        val result = state.finish()
        assertFalse(result.incomplete)
        assertNull(result.reasoning)
        val output = result.replayOutput!!
        assertEquals(5, output.length())
        assertEquals("", output.getJSONObject(0).getString("thinking"))
        assertEquals("opaque-signature", output.getJSONObject(0).getString("signature"))
        assertEquals("unmodified-data", output.getJSONObject(1).getString("data"))
        assertEquals("Reading the files.", output.getJSONObject(2).getString("text"))
        assertEquals("toolu_a", output.getJSONObject(3).getString("id"))
        assertEquals("toolu_b", output.getJSONObject(4).getString("id"))
        assertEquals(2, result.toolCalls.length())
        val first = result.toolCalls.getJSONObject(0)
        val args = JSONObject(first.getString("arguments"))
        assertEquals("read_file", first.getString("name"))
        assertEquals("one.lua", args.getJSONArray("paths").getString(0))
        assertFalse(args.getBoolean("recursive"))
        assertEquals("{}", result.toolCalls.getJSONObject(1).getString("arguments"))
    }

    @Test
    fun nonStreamingMessagesPreserveNativeArgumentsAndThought() {
        val chunks = mutableListOf<String>()
        val state = AnthropicStreamState { chunks += it }
        state.event("""
            {"type":"message","role":"assistant","stop_reason":"tool_use","content":[
                {"type":"thinking","thinking":"Check the directory.","signature":"provider-signature"},
                {"type":"text","text":"Checking."},
                {"type":"tool_use","id":"toolu_ab","name":"list_files","input":{"filters":[],"depth":null}}
            ]}
        """.trimIndent())

        val result = state.finish()
        assertTrue(state.terminal)
        assertFalse(result.incomplete)
        assertEquals(listOf("Checking."), chunks)
        assertEquals("Check the directory.", result.reasoning)
        val call = result.toolCalls.getJSONObject(0)
        assertEquals("toolu_ab", call.getString("id"))
        val args = JSONObject(call.getString("arguments"))
        assertEquals(0, args.getJSONArray("filters").length())
        assertTrue(args.has("depth") && args.isNull("depth"))
    }

    @Test
    fun streamKeepsRawNumericKeysAndMergesStartAndDeltaUsage() {
        val state = AnthropicStreamState {}
        state.event("""{"type":"message_start","message":{"role":"assistant","usage":{"input_tokens":11,"cache_read_input_tokens":8,"output_tokens":1}}}""")
        val raw = """ { "1": null, "2": "two" } """
        state.addTool(0, raw)
        state.event("""{"type":"message_delta","delta":{"stop_reason":"tool_use"},"usage":{"output_tokens":9}}""")
        state.event("""{"type":"message_stop"}""")

        val result = state.finish()
        assertFalse(result.incomplete)
        assertEquals(raw, result.toolCalls.getJSONObject(0).getString("arguments"))
        assertEquals(11, result.usage!!.getInt("input_tokens"))
        assertEquals(8, result.usage.getInt("cache_read_input_tokens"))
        assertEquals(9, result.usage.getInt("output_tokens"))
    }

    @Test
    fun aClosedToolDoesNotRunBeforeTheMessageStops() {
        val state = AnthropicStreamState {}
        state.start()
        state.block(0, """{"type":"text","text":"Partial"}""")
        state.close(0)
        state.addTool(1)
        state.messageDelta("tool_use")

        assertIncomplete(state, text = "Partial")
    }

    @Test
    fun aTerminalEventCannotCompleteAnOpenBlockOrSupplyAMissingReason() {
        val openBlock = AnthropicStreamState {}
        openBlock.start()
        openBlock.block(0, """{"type":"text","text":"Partial"}""")
        openBlock.stop("end_turn")
        assertTrue(openBlock.terminal)
        assertIncomplete(openBlock, text = "Partial")

        val missingReason = AnthropicStreamState {}
        missingReason.start()
        missingReason.addTool(0)
        missingReason.event("""{"type":"message_stop"}""")
        assertIncomplete(missingReason)

        val missingBlock = AnthropicStreamState {}
        missingBlock.start()
        missingBlock.addTool(1)
        missingBlock.stop("tool_use")
        assertIncomplete(missingBlock)
    }

    @Test
    fun tokenAndContextLimitsDoNotReleaseEvenFullyFormedCalls() {
        for (reason in listOf("max_tokens", "model_context_window_exceeded")) {
            val state = AnthropicStreamState {}
            state.start()
            state.addTool(0)
            state.stop(reason)
            assertIncomplete(state)
        }
    }

    @Test
    fun malformedInputRejectsTheWholeToolBatch() {
        val invalidArguments = listOf("[]", "null", "{}{}", "{bad:1}", "{\"bad\":", "{\"bad\":[1,]}")
        for (arguments in invalidArguments) {
            val state = AnthropicStreamState {}
            state.start()
            state.addTool(0)
            state.addTool(1, arguments)
            state.stop("tool_use")
            assertIncomplete(state)
        }
    }

    @Test
    fun duplicateIdsAndUnsignedThinkingBothPreventDispatch() {
        val duplicate = AnthropicStreamState {}
        duplicate.event("""
            {"type":"message","role":"assistant","stop_reason":"tool_use","content":[
                {"type":"tool_use","id":"toolu_ab","name":"list_files","input":{}},
                {"type":"tool_use","id":"toolu_ab","name":"read_file","input":{}}
            ]}
        """.trimIndent())
        assertIncomplete(duplicate)

        val unsigned = AnthropicStreamState {}
        unsigned.start()
        unsigned.block(0, """{"type":"thinking","thinking":"Partial reasoning","signature":""}""")
        unsigned.close(0)
        unsigned.addTool(1)
        unsigned.stop("tool_use")
        assertIncomplete(unsigned)
    }

    @Test
    fun providerAndProtocolErrorsAreReported() {
        val state = AnthropicStreamState {}
        state.start()
        val remoteError = assertThrows(IllegalStateException::class.java) {
            state.event("""{"type":"error","error":{"type":"overloaded_error","message":"Overloaded"}}""")
        }
        assertEquals("Overloaded", remoteError.message)
        assertThrows(IllegalStateException::class.java) {
            state.close(3)
        }
    }

    private fun assertIncomplete(state: AnthropicStreamState, text: String = "") {
        val result = state.finish()
        assertTrue(result.incomplete)
        assertEquals(text, result.text)
        assertEquals(0, result.toolCalls.length())
        assertNull(result.replayOutput)
    }

    private fun AnthropicStreamState.event(encoded: String) = accept(JSONObject(encoded))

    private fun AnthropicStreamState.start() = event("""
        {"type":"message_start","message":{"type":"message","role":"assistant","content":[],"stop_reason":null}}
    """.trimIndent())

    private fun AnthropicStreamState.block(index: Int, content: String) = event(
        """{"type":"content_block_start","index":$index,"content_block":$content}"""
    )

    private fun AnthropicStreamState.delta(index: Int, type: String, field: String, value: String) = accept(
        JSONObject().put("type", "content_block_delta").put("index", index).put(
            "delta", JSONObject().put("type", type).put(field, value)
        )
    )

    private fun AnthropicStreamState.close(index: Int) = event("""{"type":"content_block_stop","index":$index}""")

    private fun AnthropicStreamState.messageDelta(reason: String) = event(
        """{"type":"message_delta","delta":{"stop_reason":"$reason"}}"""
    )

    private fun AnthropicStreamState.stop(reason: String) {
        messageDelta(reason)
        event("""{"type":"message_stop"}""")
    }

    private fun AnthropicStreamState.addTool(index: Int, arguments: String = "{}") {
        block(index, """{"type":"tool_use","id":"toolu_$index","name":"list_files","input":{}}""")
        delta(index, "input_json_delta", "partial_json", arguments)
        close(index)
    }
}
