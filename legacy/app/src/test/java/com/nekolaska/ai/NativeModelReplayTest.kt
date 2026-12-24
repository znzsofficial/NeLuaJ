package com.nekolaska.ai

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.luaj.android.json
import org.luaj.lib.jse.JsePlatform
import java.io.File

class NativeModelReplayTest {
    private fun request(protocol: String, rawOutput: String): JSONObject {
        val assets = sequenceOf(File("src/main/assets"), File("legacy/app/src/main/assets")).first { it.isDirectory }
        val globals = JsePlatform.standardGlobals()
        globals.load(json())
        globals.set("ASSETS", assets.absolutePath.replace('\\', '/') + "/")
        globals.set("WIRE_PROTOCOL", protocol)
        globals.set("RAW_OUTPUT", rawOutput)
        val payload = globals.load(
            """
            package.path = ASSETS .. "?.lua;" .. package.path
            local ModelProtocol = require("mods.agent.ModelProtocol")
            local cfg = {
              getProtocol = function() return WIRE_PROTOCOL end,
              getApiUrl = function() return "https://relay.example/proxy" end,
              getApiKey = function() return "api-key" end,
              getModel = function() return "test-model" end,
              getMaxTokens = function() return 256 end,
              getTemperature = function() return 0.7 end,
              getBuiltinTools = function()
                return {{type="function",["function"]={name="read_file",parameters={type="object"}}}}
              end,
              getMcpTools = function() return {} end,
            }
            local _, target = ModelProtocol.request(cfg, {{role="user", content="Read"}}, {}, true)
            local body = ModelProtocol.request(cfg, {
              {role="user",content="Read"},
              {role="assistant", response_origin=target.origin, response_output=json.decode(RAW_OUTPUT),
                tool_calls={{id="call_shape",["function"]={name="read_file",arguments='{"empty":[],"nullField":null}'}}}},
              {role="tool",tool_call_id="call_shape",content="error message",tool_ok=false},
            }, {}, true)
            return json.encode(body)
            """.trimIndent(),
            "NativeModelReplayTest"
        ).call().tojstring()
        return JSONObject(payload)
    }

    @Test
    fun anthropicReplayPreservesEmptyArraysNullAndErrorStatus() {
        val body = request(
            "anthropic",
            """[{"type":"tool_use","id":"call_shape","name":"read_file","input":{"empty":[],"nullField":null}}]""",
        )
        val messages = body.getJSONArray("messages")
        val input = messages.getJSONObject(1).getJSONArray("content").getJSONObject(0).getJSONObject("input")
        assertEquals(0, input.getJSONArray("empty").length())
        assertTrue(input.has("nullField") && input.isNull("nullField"))
        assertTrue(messages.getJSONObject(2).getJSONArray("content").getJSONObject(0).getBoolean("is_error"))
    }

    @Test
    fun geminiReplayPreservesSignedPartAndItsOriginalArgumentShape() {
        val body = request(
            "gemini",
            """[{"functionCall":{"id":"call_shape","name":"read_file","args":{"empty":[],"nullField":null}},"thoughtSignature":"signature"}]""",
        )
        val contents = body.getJSONArray("contents")
        val part = contents.getJSONObject(1).getJSONArray("parts").getJSONObject(0)
        assertEquals("signature", part.getString("thoughtSignature"))
        val args = part.getJSONObject("functionCall").getJSONObject("args")
        assertEquals(0, args.getJSONArray("empty").length())
        assertTrue(args.has("nullField") && args.isNull("nullField"))
        assertEquals("call_shape", contents.getJSONObject(2).getJSONArray("parts").getJSONObject(0)
            .getJSONObject("functionResponse").getString("id"))
    }
}
