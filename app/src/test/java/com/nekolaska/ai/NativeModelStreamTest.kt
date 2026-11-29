package com.nekolaska.ai

import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class NativeModelStreamTest {
    private class RecordingState : NativeModelStream {
        val events = mutableListOf<JSONObject>()
        override fun accept(event: JSONObject) { events.add(event) }
        override fun finish() = NativeModelResponse(events.joinToString(" ") { it.optString("text") })
    }

    @Test
    fun reassemblesMultilineEventsAndIgnoresAnUnterminatedFrame() {
        val state = RecordingState()
        val source = Buffer().writeUtf8(
            "\uFEFF: keepalive\r\n\r\nevent: content\r\ndata: {\r\ndata: \"text\":\"hello\"}\r\n\r\n" +
                "data: {\"text\":\"uncommitted\"}\n"
        )
        assertEquals("hello", readNativeModelStream(source, state).text)
    }

    @Test
    fun acceptsNonStreamingJsonAndRejectsHttpSuccessWithHtml() {
        val source = Buffer().writeUtf8("\n{\n  \"text\": \"complete\"\n}")
        assertEquals("complete", readNativeModelStream(source, RecordingState()).text)
        val chunkArray = Buffer().writeUtf8("[{\"text\":\"first\"},{\"text\":\"second\"}]")
        assertEquals("first second", readNativeModelStream(chunkArray, RecordingState()).text)
        assertThrows(IllegalStateException::class.java) {
            readNativeModelStream(Buffer().writeUtf8("<html>upstream login</html>"), RecordingState())
        }
    }

    @Test
    fun stopsAtTheProvidersTerminalEvent() {
        val state = object : NativeModelStream {
            override var terminal = false
            override fun accept(event: JSONObject) { terminal = event.getString("type") == "done" }
            override fun finish() = NativeModelResponse("done", incomplete = !terminal)
        }
        val source = Buffer().writeUtf8("data: {\"type\":\"done\"}\n\ndata: invalid\n\n")
        assertEquals(false, readNativeModelStream(source, state).incomplete)
    }

    @Test
    fun malformedInlineArgumentsAreNeverRepairedByPlatformJson() {
        val anthropic = """{"type":"message","role":"assistant","stop_reason":"tool_use","content":[
            {"type":"tool_use","id":"toolu_test","name":"read_file","input":{"bad":[1,]}}]}"""
        val gemini = """{"candidates":[{"content":{"parts":[
            {"functionCall":{"name":"read_file","args":{"bad":[1,]}}}]},"finishReason":"STOP"}]}"""
        assertThrows(IllegalStateException::class.java) {
            readNativeModelStream(Buffer().writeUtf8(anthropic), AnthropicStreamState {})
        }
        assertThrows(IllegalStateException::class.java) {
            readNativeModelStream(Buffer().writeUtf8("data: ${gemini.replace("\n", "")}\n\n"), GeminiStreamState {})
        }
    }
}
