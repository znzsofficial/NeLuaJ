package com.nekolaska.ai

import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenAIStreamTest {
    @Test
    fun chatAssemblesToolFragmentsAndStopsAtFinishReasonWithoutWaitingForDone() {
        val chunks = mutableListOf<String>()
        val source = events(
            """{"choices":[{"delta":{"content":"Checking."},"finish_reason":null}]}""",
            """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_a","function":{"name":"read_file","arguments":"{\"path\":"}}]}}]}""",
            """{"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"name":"","arguments":"\"main.lua\"}"}}]}}]}""",
            """{"choices":[{"delta":{},"finish_reason":"tool_calls"}]}""",
            """{"error":{"message":"Must not read beyond terminal"}}""",
        )
        val result = readOpenAIModelStream(source, OpenAIStreamProtocol.CHAT) { chunks += it }
        assertEquals(listOf("Checking."), chunks)
        assertFalse(result.incomplete)
        val call = result.toolCalls.getJSONObject(0)
        assertEquals("read_file", call.getString("name"))
        assertEquals("call_a", call.getString("id"))
        assertEquals("main.lua", JSONObject(call.getString("arguments")).getString("path"))
        assertTrue(source.readUtf8().contains("Must not read"))
    }

    @Test
    fun chatDoneCanCompleteButBareEofOrTruncatedArgumentsCannot() {
        val text = """{"choices":[{"delta":{"content":"Partial"}}]}"""
        val call = """{"choices":[{"delta":{"function_call":{"name":"list_dir","arguments":"{}"}}}]}"""
        val unfinished = """{"choices":[{"delta":{"function_call":{"name":"list_dir","arguments":"{\"path\":"}}}]}"""
        val reasonLength = """{"choices":[{"delta":{},"finish_reason":"length"}]}"""

        val done = readOpenAIModelStream(events(text, call, "[DONE]"), OpenAIStreamProtocol.CHAT) {}
        assertFalse(done.incomplete)
        assertTrue(done.toolCalls.getJSONObject(0).getBoolean("legacy_function_call"))
        assertIncomplete(events(text, call), OpenAIStreamProtocol.CHAT, "Partial")
        assertIncomplete(events(text, unfinished, "[DONE]"), OpenAIStreamProtocol.CHAT, "Partial")
        assertIncomplete(events(text, call, reasonLength), OpenAIStreamProtocol.CHAT, "Partial")
    }

    @Test
    fun chatAcceptsRelayMessagesFlatPacketsAndNonStreamingJson() {
        val fullMessage = """
            {"object":"chat.completion","choices":[{"message":{"role":"assistant","content":"Complete",
              "tool_calls":[{"id":"call_a","function":{"name":"list_dir","arguments":{"path":"."}}}]}}]}
        """.trimIndent()
        val result = readOpenAIModelStream(Buffer().writeUtf8(fullMessage), OpenAIStreamProtocol.CHAT) {}
        assertFalse(result.incomplete)
        assertEquals("Complete", result.text)
        assertEquals("{\"path\":\".\"}", result.toolCalls.getJSONObject(0).getString("arguments"))

        val relay = readOpenAIModelStream(events(
            """{"choices":[{"delta":{"content":"Checking"},"tool_call":{"id":"call_b","name":"read_file","arguments":{"path":"main.lua"}}}]}""",
            """{"choices":[{"finish_reason":"stop"}]}""",
        ), OpenAIStreamProtocol.CHAT) {}
        assertFalse(relay.incomplete)
        assertEquals("Checking", relay.text)
        assertEquals("call_b", relay.toolCalls.getJSONObject(0).getString("id"))

        val snapshot = readOpenAIModelStream(events(
            """{"object":"chat.completion.chunk","choices":[{"delta":{"content":"Com"}}]}""",
            fullMessage.lineSequence().joinToString(" "),
        ), OpenAIStreamProtocol.CHAT) {}
        assertFalse(snapshot.incomplete)
        assertEquals("Complete", snapshot.text)

        val missingArgs = fullMessage.replace(",\"arguments\":{\"path\":\".\"}", "")
        assertIncomplete(Buffer().writeUtf8(missingArgs), OpenAIStreamProtocol.CHAT, "Complete")
    }

    @Test
    fun responsesUseAuthoritativeOutputAndStopAtCompleted() {
        val source = events(
            """{"type":"response.output_text.delta","delta":"Re"}""",
            """{"type":"response.output_item.added","output_index":0,"item":{"type":"function_call","id":"fc_stale","call_id":"call_stale","name":"old","arguments":"{}"}}""",
            """{"type":"response.completed","response":{"status":"completed","output":[{"type":"reasoning","id":"rs_1","encrypted_content":"opaque"},{"type":"message","content":[{"type":"output_text","text":"Ready"}]},{"type":"function_call","id":"fc_a","call_id":"call_a","name":"list_dir","arguments":"{}"}]}}""",
            """{"error":{"message":"Must not read beyond terminal"}}""",
        )
        val result = readOpenAIModelStream(source, OpenAIStreamProtocol.RESPONSES) {}
        assertFalse(result.incomplete)
        assertEquals("Ready", result.text)
        assertEquals(1, result.toolCalls.length())
        assertEquals("fc_a", result.toolCalls.getJSONObject(0).getString("item_id"))
        assertEquals("opaque", result.replayOutput!!.getJSONObject(0).getString("encrypted_content"))
        assertTrue(source.readUtf8().contains("Must not read"))
    }

    @Test
    fun responsesRequireAResponseTerminalEvenWhenAnItemWasCompleted() {
        val text = """{"type":"response.output_text.delta","delta":"Partial"}"""
        val item = """{"type":"response.output_item.done","output_index":0,"item":{"type":"function_call","id":"fc_a","call_id":"call_a","name":"list_dir","arguments":"{}"}}"""
        for (reason in listOf(null, "[DONE]", """{"type":"response.incomplete"}""", """{"type":"response.cancelled"}""")) {
            val source = if (reason == null) events(text, item) else events(text, item, reason)
            assertIncomplete(source, OpenAIStreamProtocol.RESPONSES, "Partial")
        }
        val contradictory = events(text, item, """{"type":"response.completed","response":{"status":"in_progress"}}""",
            """{"error":{"message":"Must not read beyond terminal"}}""")
        assertIncomplete(contradictory, OpenAIStreamProtocol.RESPONSES, "Partial")

        val completed = readOpenAIModelStream(events(text, item, """{"type":"response.completed"}"""), OpenAIStreamProtocol.RESPONSES) {}
        assertFalse(completed.incomplete)
        assertEquals("call_a", completed.toolCalls.getJSONObject(0).getString("id"))
        assertIncomplete(events(text, item.replace(".done", ".added"), """{"type":"response.completed"}"""),
            OpenAIStreamProtocol.RESPONSES, "Partial")
    }

    @Test
    fun explicitProtocolsIgnoreWrongPacketsAndLegacyCanAutodetectEither() {
        val chat = """{"choices":[{"message":{"content":"Chat"},"finish_reason":"stop"}]}"""
        val responses = """{"type":"response.completed","response":{"output":[{"type":"message","content":[{"type":"output_text","text":"Responses"}]}]}}"""
        assertIncomplete(events(chat), OpenAIStreamProtocol.RESPONSES, "")
        assertIncomplete(events(responses), OpenAIStreamProtocol.CHAT, "")
        assertEquals("Chat", readOpenAIModelStream(events(responses, chat), OpenAIStreamProtocol.CHAT) {}.text)
        assertEquals("Responses", readOpenAIModelStream(events(chat, responses), OpenAIStreamProtocol.RESPONSES) {}.text)
        assertEquals("Chat", readOpenAIModelStream(events(chat), OpenAIStreamProtocol.AUTO) {}.text)
        assertEquals("Responses", readOpenAIModelStream(events(responses), OpenAIStreamProtocol.AUTO) {}.text)
    }

    @Test
    fun responsesSupportWholeJsonAndExplicitErrors() {
        val source = Buffer().writeUtf8("""
            {"object":"response","status":"completed","output":[
              {"type":"function_call","call_id":"call_a","name":"list_dir","arguments":"{}"}
            ]}
        """.trimIndent())
        val result = readOpenAIModelStream(source, OpenAIStreamProtocol.RESPONSES) {}
        assertFalse(result.incomplete)
        assertEquals(1, result.toolCalls.length())

        val failed = assertThrows(IllegalStateException::class.java) {
            readOpenAIModelStream(events("""{"type":"response.failed","response":{"error":{"message":"Provider failed"}}}"""),
                OpenAIStreamProtocol.RESPONSES) {}
        }
        assertEquals("Provider failed", failed.message)
    }

    @Test
    fun responsesRetainTextFromMessageSnapshotsWithoutACompletionEvent() {
        val source = Buffer().writeUtf8(
            "event: response.output_item.done\r\ndata: {\r\n" +
                "data: \"item\":{\"type\":\"message\",\"content\":[{\"type\":\"output_text\",\"text\":\"Partial\"}]}}\r\n\r\n"
        )
        assertIncomplete(source, OpenAIStreamProtocol.RESPONSES, "Partial")
    }

    private fun events(vararg lines: String) = Buffer().writeUtf8(lines.joinToString("") { "data: $it\n" })

    private fun assertIncomplete(source: Buffer, protocol: OpenAIStreamProtocol, text: String) {
        val result = readOpenAIModelStream(source, protocol) {}
        assertTrue(result.incomplete)
        assertEquals(text, result.text)
        assertEquals(0, result.toolCalls.length())
        assertNull(result.replayOutput)
    }
}
