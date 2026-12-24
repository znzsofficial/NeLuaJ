package com.nekolaska.ai

import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiStreamStateTest {
    @Test
    fun nonStreamingResponsePreservesRawPartOrderAndPairsSameNameCalls() {
        val chunks = mutableListOf<String>()
        val state = GeminiStreamState(chunks::add)
        state.accept(JSONObject("""
            {"candidates":[
              {"index":0,"content":{"role":"model","parts":[
                {"text":"Planning", "thought":true,"thoughtSignature":"thought-signature"},
                {"text":"Checking both."},
                {"functionCall":{"id":"wire-1","name":"inspect","args":{"a":[],"b":null}},
                 "thoughtSignature":"opaque+/="},
                {"functionCall":{"name":"inspect"}},
                {"text":"","thoughtSignature":"empty-text-signature"}
              ]},"finishReason":"STOP"},
              {"index":1,"content":{"parts":[{"text":"ignored candidate"}]},"finishReason":"STOP"}
            ]}
        """.trimIndent()))

        val response = state.finish()
        assertTrue(state.terminal)
        assertFalse(response.incomplete)
        assertEquals(listOf("Checking both."), chunks)
        assertEquals("Checking both.", response.text)
        assertEquals("Planning", response.reasoning)
        assertEquals(2, response.toolCalls.length())
        val first = response.toolCalls.getJSONObject(0)
        val second = response.toolCalls.getJSONObject(1)
        assertEquals("wire-1", first.getString("id"))
        assertEquals("gemini_call_2", second.getString("id"))
        assertEquals("inspect", first.getString("name"))
        assertEquals("inspect", second.getString("name"))
        assertEquals("{}", second.getString("arguments"))
        val args = JSONObject(first.getString("arguments"))
        assertEquals(0, args.getJSONArray("a").length())
        assertTrue(args.has("b") && args.isNull("b"))

        val replay = response.replayOutput!!
        assertEquals(5, replay.length())
        assertTrue(replay.getJSONObject(0).getBoolean("thought"))
        assertEquals("thought-signature", replay.getJSONObject(0).getString("thoughtSignature"))
        assertEquals("Checking both.", replay.getJSONObject(1).getString("text"))
        assertEquals("opaque+/=", replay.getJSONObject(2).getString("thoughtSignature"))
        assertEquals(0, replay.getJSONObject(2).getJSONObject("functionCall").getJSONObject("args")
            .getJSONArray("a").length())
        assertFalse(replay.getJSONObject(3).getJSONObject("functionCall").has("id"))
        assertFalse(replay.getJSONObject(3).getJSONObject("functionCall").has("args"))
        assertEquals("", replay.getJSONObject(4).getString("text"))
        assertEquals("empty-text-signature", replay.getJSONObject(4).getString("thoughtSignature"))
    }

    @Test
    fun sseDeltasStayWithTheSelectedCandidateAndFinalSignatureKeepsItsOwnPart() {
        val chunks = mutableListOf<String>()
        val state = GeminiStreamState(chunks::add)
        state.accept(JSONObject("""{"usageMetadata":{"promptTokenCount":9}}"""))
        state.accept(JSONObject("""
            {"candidates":[{"index":0,"content":{"parts":[{"text":"First"}]}},
             {"index":1,"content":{"parts":[{"text":"other"}]}}]}
        """.trimIndent()))
        state.accept(JSONObject("""{"candidates":[{"index":1,"finishReason":"STOP"}]}"""))
        assertFalse(state.terminal)
        state.accept(JSONObject("""
            {"candidates":[{"index":0,"content":{"parts":[{"text":" second"}]} }]}
        """.trimIndent()))
        state.accept(JSONObject("""
            {"candidates":[{"content":{"parts":[{"thoughtSignature":"last-part"}]},"finishReason":"STOP"}],
             "usageMetadata":{"candidatesTokenCount":5}}
        """.trimIndent()))

        val response = state.finish()
        assertTrue(state.terminal)
        assertFalse(response.incomplete)
        assertEquals(listOf("First", " second"), chunks)
        assertEquals("First second", response.text)
        assertEquals(9, response.usage!!.getInt("promptTokenCount"))
        assertEquals(5, response.usage.getInt("candidatesTokenCount"))
        val replay = response.replayOutput!!
        assertEquals(3, replay.length())
        assertFalse(replay.getJSONObject(1).has("thoughtSignature"))
        assertEquals("last-part", replay.getJSONObject(2).getString("thoughtSignature"))
        assertNull(response.reasoning)
    }

    @Test
    fun vertexStyleArgumentFragmentsAssembleOneCallAtItsOriginalPosition() {
        val state = GeminiStreamState {}
        acceptParts(state, """{"text":"before"},
            {"thoughtSignature":"first-call","functionCall":{"name":"inspect","id":"wire-id","willContinue":true,
              "partialArgs":[{"jsonPath":"$.inputs[0].text","stringValue":"pa","willContinue":true}]}}""")
        assertFalse(state.terminal)
        assertEquals(0, state.finish().toolCalls.length())
        acceptParts(state, """{"functionCall":{"willContinue":true,"partialArgs":[
            {"jsonPath":"$.inputs[0].text","stringValue":"rt","willContinue":true},
            {"jsonPath":"$.inputs[0].count","numberValue":0},
            {"jsonPath":"$.inputs[1].included","boolValue":false},
            {"jsonPath":"$.missing","nullValue":null}
        ]}}""")
        acceptParts(state, """{"functionCall":{"willContinue":true,"partialArgs":[
            {"jsonPath":"$.inputs[0].text"}
        ]}}""")
        acceptParts(state, """{"functionCall":{}},{"functionCall":{"name":"inspect","args":{"once":true}}},
            {"text":"after"}""", "STOP")

        val response = state.finish()
        assertTrue(state.terminal)
        assertFalse(response.incomplete)
        assertEquals("beforeafter", response.text)
        assertEquals(2, response.toolCalls.length())
        val first = response.toolCalls.getJSONObject(0)
        assertEquals("wire-id", first.getString("id"))
        val args = JSONObject(first.getString("arguments"))
        val inputs = args.getJSONArray("inputs")
        assertEquals("part", inputs.getJSONObject(0).getString("text"))
        assertEquals(0, inputs.getJSONObject(0).getInt("count"))
        assertFalse(inputs.getJSONObject(1).getBoolean("included"))
        assertTrue(args.has("missing") && args.isNull("missing"))
        assertEquals("gemini_call_2", response.toolCalls.getJSONObject(1).getString("id"))
        val replay = response.replayOutput!!
        assertEquals(4, replay.length())
        assertEquals("first-call", replay.getJSONObject(1).getString("thoughtSignature"))
        val replayCall = replay.getJSONObject(1).getJSONObject("functionCall")
        assertFalse(replayCall.has("partialArgs"))
        assertFalse(replayCall.has("willContinue"))
        assertEquals("part", replayCall.getJSONObject("args").getJSONArray("inputs")
            .getJSONObject(0).getString("text"))
    }

    @Test
    fun maxTokensAndMissingFinishReasonsNeverDispatchEvenCompleteCalls() {
        for (finishReason in listOf(null, "", "FINISH_REASON_UNSPECIFIED", "MAX_TOKENS", "CONTINUATION")) {
            val state = GeminiStreamState {}
            acceptParts(state, """{"text":"partial"},{"functionCall":{"name":"inspect","args":{}}}""", finishReason)
            val response = state.finish()
            assertEquals(finishReason == "MAX_TOKENS" || finishReason == "CONTINUATION", state.terminal)
            assertTrue(response.incomplete)
            assertEquals("partial", response.text)
            assertEquals(0, response.toolCalls.length())
            assertNull(response.replayOutput)
        }
    }

    @Test
    fun invalidCallOrAmbiguousFragmentsDiscardTheWholeBatch() {
        val invalidGroups = listOf(
            """{"functionCall":{"name":"other","args":[]}}""",
            """{"functionCall":{"name":"other","args":"{}"}}""",
            """{"functionCall":{"name":"","args":{}}}""",
            """{"functionCall":{"name":"other","id":"call-1"}}""",
            """{"text":"bad union","functionCall":{"name":"other"}}""",
            """{"functionCall":{"name":"other","willContinue":true}}""",
            """{"functionCall":{"name":"other","partialArgs":[
                   {"jsonPath":"$.x","stringValue":"open","willContinue":true}]}}""",
            """{"functionCall":{"name":"other","partialArgs":[
                   {"jsonPath":"$.a[*]","stringValue":"ambiguous"}]}}""",
            """{"functionCall":{"name":"other","partialArgs":[
                   {"jsonPath":"$.a[1]","stringValue":"array gap"}]}}""",
            """{"functionCall":{"name":"other","partialArgs":[
                   {"jsonPath":"$.a","nullValue":null},{"jsonPath":"$.a","numberValue":5}]}}""",
            """{"functionCall":{"name":"other","willContinue":true}},
                 {"functionCall":{"name":"other","willContinue":true}},{"functionCall":{}}""",
            """{"functionCall":{"name":"other","willContinue":true}},
                 {"thoughtSignature":"late","functionCall":{}}""",
        )
        for (group in invalidGroups) {
            val state = GeminiStreamState {}
            acceptParts(state, """{"text":"visible"},{"functionCall":{"name":"valid","id":"call-1"}},$group""", "STOP")
            val response = state.finish()
            assertTrue(group, state.terminal)
            assertTrue(group, response.incomplete)
            assertEquals(group, "visible", response.text)
            assertEquals(group, 0, response.toolCalls.length())
            assertNull(group, response.replayOutput)
        }
    }

    @Test
    fun terminalFrameWithInvalidToolInputStopsReadingWithoutDispatching() {
        val source = Buffer().writeUtf8(
            "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"visible\"}," +
                "{\"functionCall\":{\"name\":\"read_file\",\"args\":[]}}]},\"finishReason\":\"STOP\"}]}\n\n" +
                "data: invalid trailing frame\n\n",
        )
        val response = readNativeModelStream(source, GeminiStreamState {})
        assertTrue(response.incomplete)
        assertEquals("visible", response.text)
        assertEquals(0, response.toolCalls.length())
        assertNull(response.replayOutput)
    }

    @Test
    fun rejectsProviderErrorsSafetyBlocksAndOtherProtocols() {
        val error = assertThrows(IllegalStateException::class.java) {
            GeminiStreamState {}.accept(JSONObject("""{"error":{"code":403,"message":"gemini denied"}}"""))
        }
        assertEquals("gemini denied", error.message)
        for (event in listOf(
            """{"type":"error","message":"stream error"}""",
            """{"promptFeedback":{"blockReason":"SAFETY"}}""",
            """{"candidates":[{"finishReason":"MALFORMED_FUNCTION_CALL"}]}""",
            """{"choices":[{"message":{"content":"not Gemini"}}]}""",
        )) {
            assertThrows(IllegalStateException::class.java) { GeminiStreamState {}.accept(JSONObject(event)) }
        }
    }

    private fun acceptParts(state: GeminiStreamState, parts: String, reason: String? = null) {
        val candidate = JSONObject("""{"content":{"role":"model","parts":[$parts]}}""")
        if (reason != null) candidate.put("finishReason", reason)
        state.accept(JSONObject("""{"candidates":[$candidate]}"""))
    }
}
