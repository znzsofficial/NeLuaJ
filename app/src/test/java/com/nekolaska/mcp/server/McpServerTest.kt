package com.nekolaska.mcp.server

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class McpServerTest {
    private val calls = AtomicInteger()
    private val backend = object : McpProtocolAdapter.Backend {
        override fun tools() = JSONArray().put(JSONObject().put("name", "echo").put("inputSchema", JSONObject().put("type", "object")))
        override fun call(name: String, args: JSONObject): JSONObject {
            calls.incrementAndGet()
            return JSONObject().put("content", JSONArray()).put("structuredContent", args)
        }
        override fun resources() = JSONArray().put(JSONObject().put("uri", "neluaj://docs/test").put("name", "test"))
        override fun readResource(uri: String) = JSONObject().put("contents", JSONArray().put(JSONObject().put("uri", uri).put("text", "hello")))
    }
    private val token = "0123456789abcdef0123456789abcdef"
    private val version = McpProtocolAdapter.VERSION
    private fun request(method: String, params: JSONObject = JSONObject(), id: Any = 7) = JSONObject()
        .put("jsonrpc", "2.0").put("id", id).put("method", method).put("params", params).toString()

    private fun cancellation(id: Any?) = JSONObject().put("jsonrpc", "2.0").put("method", "notifications/cancelled")
        .put("params", JSONObject().put("requestId", id ?: JSONObject.NULL))

    @Test fun negotiationMethodsAndNotifications() {
        val adapter = McpProtocolAdapter(backend)
        val init = adapter.handle(request("initialize", JSONObject().put("protocolVersion", "future")
            .put("capabilities", JSONObject()).put("clientInfo", JSONObject().put("name", "test").put("version", "1"))), null)
        assertEquals(version, init.body!!.getJSONObject("result").getString("protocolVersion"))
        for (method in listOf("ping", "tools/list", "resources/list", "resources/templates/list")) {
            assertTrue(adapter.handle(request(method), version).body!!.has("result"))
        }
        assertEquals(202, adapter.handle("""{"jsonrpc":"2.0","method":"notifications/initialized"}""", version).status)
        assertNull(adapter.handle("""{"jsonrpc":"2.0","method":"tools/call","params":{"name":"echo"}}""", version).body)
        assertEquals(0, calls.get())
        assertTrue(adapter.handle(request("tools/call", JSONObject().put("name", "echo")), version).body!!.has("result"))
        assertEquals(1, calls.get())
        assertTrue(adapter.handle(request("resources/read", JSONObject().put("uri", "neluaj://docs/test")), version).body!!.has("result"))
    }

    @Test fun invalidRequestsNeverExecuteBackend() {
        val adapter = McpProtocolAdapter(backend)
        assertEquals(400, adapter.handle("[]", version).status)
        assertEquals(400, adapter.handle("{", version).status)
        assertEquals(400, adapter.handle(request("ping"), null).status)
        assertEquals(400, adapter.handle(request("ping"), "2026-07-28").status)
        assertEquals(-32601, adapter.handle(request("missing"), version).body!!.getJSONObject("error").getInt("code"))
        assertEquals(-32602, adapter.handle(request("tools/call", JSONObject().put("name", "missing")), version).body!!.getJSONObject("error").getInt("code"))
        assertEquals(-32602, adapter.handle(request("tools/call", JSONObject().put("name", "echo").put("arguments", JSONArray())), version).body!!.getJSONObject("error").getInt("code"))
        assertEquals(0, calls.get())
    }

    @Test fun cancellationRequiresSessionAndPreservesIdType() {
        val cancelled = mutableListOf<Any>()
        val callIds = mutableListOf<Any>()
        val cancellable = object : McpProtocolAdapter.Backend by backend {
            override fun cancel(requestId: Any) { cancelled.add(requestId) }
            override fun callWithRequestId(requestId: Any, name: String, args: JSONObject): JSONObject {
                callIds.add(requestId)
                return backend.call(name, args)
            }
        }
        val adapter = McpProtocolAdapter(cancellable)
        val params = JSONObject().put("name", "echo")
        val call = request("tools/call", params)
        for (field in listOf("result", "error")) {
            val mixedCall = JSONObject(call).put(field, JSONObject()).toString()
            assertEquals(400, adapter.handle(mixedCall, version, "first").status)
            val mixedCancel = cancellation(7).put(field, JSONObject()).toString()
            assertEquals(400, adapter.handle(mixedCancel, version, "first").status)
        }
        assertTrue(callIds.isEmpty() && cancelled.isEmpty())
        repeat(2) { adapter.handle(call, version) }
        adapter.handle(call, version, "first")
        adapter.handle(request("tools/call", params, id = "7"), version, "first")
        adapter.handle(call, version, "second")
        assertEquals(5, callIds.toSet().size)

        assertEquals(202, adapter.handle(cancellation(7).toString(), version).status)
        assertTrue(cancelled.isEmpty())
        for (id in listOf<Any>(7, "7")) {
            val result = adapter.handle(cancellation(id).toString(), version, "first")
            assertEquals(202, result.status)
            assertNull(result.body)
        }
        assertEquals(callIds.subList(2, 4), cancelled)
        for (invalid in listOf(null, JSONObject(), JSONArray(), true, 1.5)) {
            val result = adapter.handle(cancellation(invalid).toString(), version, "first")
            assertEquals(400, result.status)
            assertNull(result.body)
        }
        val asRequest = adapter.handle(cancellation(7).put("id", "cancel-request").toString(), version, "first")
        assertEquals(-32601, asRequest.body!!.getJSONObject("error").getInt("code"))
        assertEquals(2, cancelled.size)
    }

    @Test fun toolFailuresAreResultsAndDoNotLeakBackendDetails() {
        val failing = object : McpProtocolAdapter.Backend by backend {
            override fun call(name: String, args: JSONObject): JSONObject = error("secret/path/token")
            override fun callWithRequestId(requestId: Any, name: String, args: JSONObject) = call(name, args)
        }
        val result = McpProtocolAdapter(failing).handle(request("tools/call", JSONObject().put("name", "echo")), version)
        assertEquals(200, result.status)
        assertTrue(result.body!!.getJSONObject("result").getBoolean("isError"))
        assertFalse(result.body.toString().contains("secret/path/token"))
    }

    @Test fun successAndLocalizedFailureUseTheSameFixedLengthUtf8Framing() {
        val responding = object : McpProtocolAdapter.Backend by backend {
            override fun callWithRequestId(requestId: Any, name: String, args: JSONObject): JSONObject {
                val error = args.getBoolean("fail")
                val text = if (error) "文件版本已变化，请重新读取" else "Ready"
                val result = JSONObject().put("isError", error).put("content", JSONArray().put(
                    JSONObject().put("type", "text").put("text", text)
                ))
                if (error) result.put("structuredContent", JSONObject().put("error", JSONObject().put("code", "CONFLICT")))
                return result
            }
        }
        val traces = ConcurrentLinkedQueue<McpServerHost.ToolReply>()
        val recorded = CountDownLatch(4)
        val host = McpServerHost(token, responding, 0, recordToolReply = { traces.add(it); recorded.countDown() })
        host.start()
        try {
            val sessionId = initializeSession(host)
            val expectedStates = mutableMapOf<String, Boolean>()
            for (gzip in listOf(false, true)) {
                for (fail in listOf(false, true)) {
                    val id = "call-$gzip-$fail"
                    val params = JSONObject().put("name", "echo").put("arguments", JSONObject().put("fail", fail))
                    val response = exchange(host, request("tools/call", params, id),
                        sessionId = sessionId, extra = if (gzip) "Accept-Encoding: gzip\r\n" else "")
                    assertTrue(response.startsWith("HTTP/1.1 200"))
                    val headers = response.substringBefore("\r\n\r\n").lineSequence().drop(1).associate {
                        it.substringBefore(':').lowercase() to it.substringAfter(':').trim()
                    }
                    val body = response.substringAfter("\r\n\r\n")
                    assertEquals("application/json", headers["content-type"])
                    assertEquals(body.toByteArray(Charsets.UTF_8).size.toString(), headers["content-length"])
                    assertFalse(headers.containsKey("transfer-encoding"))
                    assertFalse(headers.containsKey("content-encoding"))
                    expectedStates[checkNotNull(headers[McpServerHost.TRACE_HEADER.lowercase()])] = fail
                    val envelope = JSONObject(body)
                    assertEquals(id, envelope.getString("id"))
                    val result = envelope.getJSONObject("result")
                    assertEquals(fail, result.getBoolean("isError"))
                    val expected = if (fail) "文件版本已变化，请重新读取" else "Ready"
                    assertEquals(expected, result.getJSONArray("content").getJSONObject(0).getString("text"))
                }
            }
            assertTrue(recorded.await(2, TimeUnit.SECONDS))
            assertEquals(4, expectedStates.size)
            for (trace in traces) {
                val fail = expectedStates.getValue(trace.traceId)
                assertEquals(200, trace.httpStatus)
                assertEquals(!fail, trace.success)
                assertEquals(if (fail) "CONFLICT" else null, trace.errorCode)
                assertFalse(trace.deadlineReached)
            }
        } finally { host.stop() }
    }

    @Test fun onlyExplicitBrowserOriginIsAllowed() {
        val host = McpServerHost(token, backend, 0, allowedOrigins = setOf("http://localhost:6274"))
        host.start()
        try {
            assertTrue(exchange(host, extra = "Origin: http://localhost:6274\r\n").startsWith("HTTP/1.1 200"))
            assertTrue(exchange(host, extra = "Origin: http://localhost:6275\r\n").startsWith("HTTP/1.1 403"))
            assertTrue(exchange(host, extra = "Origin: null\r\n").startsWith("HTTP/1.1 403"))
        } finally { host.stop() }
    }

    @Test fun explicitTokenlessModeStillEnforcesLoopbackHostAndOrigin() {
        val host = McpServerHost("", backend, 0, requireToken = false)
        host.start()
        try {
            assertTrue(exchange(host, auth = null).startsWith("HTTP/1.1 200"))
            assertTrue(exchange(host, auth = null, extra = "Origin: https://example.org\r\n").startsWith("HTTP/1.1 403"))
            assertTrue(exchange(host, auth = null, hostHeader = "example.org").startsWith("HTTP/1.1 403"))
        } finally { host.stop() }
        assertTrue(runCatching { McpServerHost("", backend, 0) }.isFailure)
    }

    private fun exchange(host: McpServerHost, body: String = request("ping"), method: String = "POST", auth: String? = token,
                         extra: String = "", hostHeader: String = "127.0.0.1:${host.getPort()}", length: Int = body.toByteArray().size,
                         protocolVersion: String? = version, sessionId: String? = null): String {
        return Socket("127.0.0.1", host.getPort()).use { socket ->
            socket.soTimeout = 4000
            val authorization = auth?.let { "Authorization: Bearer $it\r\n" }.orEmpty()
            val protocol = protocolVersion?.let { "MCP-Protocol-Version: $it\r\n" }.orEmpty()
            val mcpSession = sessionId?.let { "Mcp-Session-Id: $it\r\n" }.orEmpty()
            val headers = "$method /mcp HTTP/1.1\r\nHost: $hostHeader\r\n$authorization" +
                "Content-Type: application/json\r\nAccept: application/json, text/event-stream\r\n" +
                "$protocol${mcpSession}Content-Length: $length\r\n$extra\r\n"
            socket.getOutputStream().write((headers + body).toByteArray())
            socket.getInputStream().readBytes().toString(Charsets.UTF_8)
        }
    }

    private fun initializeSession(host: McpServerHost): String {
        val params = JSONObject().put("protocolVersion", version).put("capabilities", JSONObject())
            .put("clientInfo", JSONObject().put("name", "test").put("version", "1"))
        val response = exchange(host, request("initialize", params, id = "init"), protocolVersion = null)
        assertTrue(response.startsWith("HTTP/1.1 200"))
        assertEquals(version, JSONObject(response.substringAfter("\r\n\r\n")).getJSONObject("result").getString("protocolVersion"))
        val sessionId = response.substringBefore("\r\n\r\n").lineSequence()
            .firstOrNull { it.substringBefore(':').equals("Mcp-Session-Id", ignoreCase = true) }
            ?.substringAfter(':')?.trim().orEmpty()
        assertTrue(sessionId.isNotEmpty() && sessionId.all { it.code in 0x21..0x7e })
        assertTrue(exchange(host, body = """{"jsonrpc":"2.0","method":"notifications/initialized"}""",
            sessionId = sessionId).startsWith("HTTP/1.1 202"))
        return sessionId
    }

    @Test fun httpSecurityLimitsAndRestart() {
        val host = McpServerHost(token, backend, 0, maxBodyBytes = 256)
        host.start()
        val oldSession = try {
            assertTrue(host.isRunning())
            assertTrue(exchange(host).startsWith("HTTP/1.1 200"))
            assertTrue(exchange(host, auth = "bad").startsWith("HTTP/1.1 401"))
            assertTrue(exchange(host, extra = "Origin: https://evil.example\r\n").startsWith("HTTP/1.1 403"))
            assertTrue(exchange(host, hostHeader = "evil.example").startsWith("HTTP/1.1 403"))
            assertTrue(exchange(host, method = "GET").startsWith("HTTP/1.1 405"))
            // A claimed oversized body is rejected without waiting to receive it.
            assertTrue(exchange(host, body = "", length = 257).startsWith("HTTP/1.1 413"))
            assertTrue(exchange(host, extra = "Transfer-Encoding: chunked\r\n").startsWith("HTTP/1.1 400"))
            assertTrue(exchange(host, body = "[]").startsWith("HTTP/1.1 400"))
            val notification = exchange(host, body = """{"jsonrpc":"2.0","method":"notifications/initialized"}""")
            assertTrue(notification.startsWith("HTTP/1.1 202"))
            assertEquals("", notification.substringAfter("\r\n\r\n"))
            initializeSession(host)
        } finally { host.stop() }
        assertFalse(host.isRunning())
        host.start()
        try {
            assertTrue(exchange(host, sessionId = oldSession).startsWith("HTTP/1.1 404"))
            assertTrue(exchange(host).startsWith("HTTP/1.1 200"))
            val newSession = initializeSession(host)
            assertNotEquals(oldSession, newSession)
            assertTrue(exchange(host, method = "GET", sessionId = newSession).startsWith("HTTP/1.1 405"))
            assertTrue(exchange(host, method = "DELETE", sessionId = newSession).startsWith("HTTP/1.1 405"))
            val resources = exchange(host, request("resources/list"), sessionId = newSession)
            assertTrue(resources.startsWith("HTTP/1.1 200"))
            assertTrue(resources.contains("neluaj://docs/test"))
        } finally { host.stop() }
    }

    @Test(timeout = 10000) fun sameRequestIdDoesNotCancelAnotherSessionsEditorCall() {
        val inFlight = ConcurrentHashMap<Any, AtomicBoolean>()
        val queued = ConcurrentHashMap<String, Runnable>()
        val released = ConcurrentLinkedQueue<String>()
        val callbacksPosted = CountDownLatch(2)
        val resumeWaiters = CountDownLatch(1)
        val cancellable = object : McpProtocolAdapter.Backend by backend {
            override fun cancel(requestId: Any) { inFlight[requestId]?.set(true) }

            override fun callWithRequestId(requestId: Any, name: String, args: JSONObject): JSONObject {
                val client = args.getString("client")
                val cancelled = AtomicBoolean(false)
                check(inFlight.putIfAbsent(requestId, cancelled) == null)
                val task = McpUiCall({ released.add(client) }) { call(name, args) }
                return try {
                    task.await(5_000, post = { callback ->
                        queued[client] = callback
                        callbacksPosted.countDown()
                        // The editor can see the cancellation before the HTTP waiter polls again.
                        check(resumeWaiters.await(5, TimeUnit.SECONDS))
                    }, cancelled = cancelled::get)
                } finally { inFlight.remove(requestId, cancelled) }
            }
        }
        val host = McpServerHost(token, cancellable, 0)
        val clients = Executors.newFixedThreadPool(2)
        try {
            host.start()
            val firstSession = initializeSession(host)
            val secondSession = initializeSession(host)
            assertNotEquals(firstSession, secondSession)
            val first = clients.submit<String> {
                val params = JSONObject().put("name", "echo").put("arguments", JSONObject().put("client", "first"))
                exchange(host, request("tools/call", params), sessionId = firstSession)
            }
            val second = clients.submit<String> {
                val params = JSONObject().put("name", "echo").put("arguments", JSONObject().put("client", "second"))
                exchange(host, request("tools/call", params), sessionId = secondSession)
            }
            assertTrue(callbacksPosted.await(2, TimeUnit.SECONDS))
            val cancel = cancellation(7).toString()
            assertTrue(exchange(host, body = cancel).startsWith("HTTP/1.1 202"))
            assertTrue(exchange(host, body = cancel, sessionId = firstSession).startsWith("HTTP/1.1 202"))
            queued.getValue("first").run()
            queued.getValue("second").run()
            assertEquals(1, calls.get())
            assertEquals(listOf("first", "second"), released.toList())
            resumeWaiters.countDown()
            val firstResult = JSONObject(first.get(4, TimeUnit.SECONDS).substringAfter("\r\n\r\n")).getJSONObject("result")
            val secondResult = JSONObject(second.get(4, TimeUnit.SECONDS).substringAfter("\r\n\r\n")).getJSONObject("result")
            assertTrue(firstResult.getBoolean("isError"))
            assertEquals("second", secondResult.getJSONObject("structuredContent").getString("client"))
        } finally {
            resumeWaiters.countDown()
            host.stop()
            clients.shutdownNow()
        }
    }

    @Test fun slowConnectionsExpireAndCapacityRecovers() {
        val host = McpServerHost(token, backend, 0, maxConnections = 1, requestTimeoutMillis = 200)
        host.start()
        try {
            Socket("127.0.0.1", host.getPort()).use { socket ->
                socket.soTimeout = 2000
                socket.getOutputStream().write("POST /mcp HTTP/1.1\r\n".toByteArray())
                // Absolute deadline applies even before authentication/complete headers.
                assertEquals(-1, socket.getInputStream().read())
            }
        } finally { host.stop() }
    }

    @Test(timeout = 10000) fun timedOutUiCallsDoNotExhaustHttpWorkers() {
        val queued = java.util.concurrent.CopyOnWriteArrayList<Runnable>()
        val released = AtomicInteger()
        val unexpectedUiCalls = AtomicInteger()
        val blockedUi = object : McpProtocolAdapter.Backend by backend {
            override fun callWithRequestId(requestId: Any, name: String, args: JSONObject): JSONObject {
                val task = McpUiCall({ released.incrementAndGet() }) {
                    unexpectedUiCalls.incrementAndGet()
                    JSONObject()
                }
                queued.add(task) // Main thread is congested: none of these can run yet.
                return task.await(20) { false }
            }
        }
        val host = McpServerHost(token, blockedUi, 0, maxConnections = 4)
        host.start()
        try {
            repeat(8) {
                val response = exchange(host, request("tools/call", JSONObject().put("name", "echo")))
                assertTrue(response.startsWith("HTTP/1.1 200"))
                assertTrue(JSONObject(response.substringAfter("\r\n\r\n")).getJSONObject("result").getBoolean("isError"))
            }
            assertTrue(exchange(host).startsWith("HTTP/1.1 200"))
            queued.forEach { it.run() } // Late callbacks must be inert.
            assertEquals(8, released.get())
            assertEquals(0, unexpectedUiCalls.get())
        } finally { host.stop() }
    }

    @Test fun connectionLimitHoldsUntilBackendActuallyFinishes() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val blocking = object : McpProtocolAdapter.Backend by backend {
            override fun callWithRequestId(requestId: Any, name: String, args: JSONObject) = call(name, args)
            override fun call(name: String, args: JSONObject): JSONObject {
                entered.countDown()
                release.await(3, TimeUnit.SECONDS)
                finished.countDown()
                return JSONObject().put("content", JSONArray())
            }
        }
        val traces = ConcurrentLinkedQueue<McpServerHost.ToolReply>()
        val recorded = CountDownLatch(1)
        val host = McpServerHost(token, blocking, 0, maxConnections = 1, requestTimeoutMillis = 500,
            recordToolReply = { traces.add(it); recorded.countDown() })
        host.start()
        try {
            val thread = Thread { try { exchange(host, request("tools/call", JSONObject().put("name", "echo"))) } catch (_: Exception) { } }
            thread.start()
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            Socket("127.0.0.1", host.getPort()).use { excess ->
                excess.soTimeout = 1500
                assertEquals(-1, excess.getInputStream().read())
            }
            thread.join(2000) // Deadline closes caller while the backend still owns its slot.
            assertFalse(thread.isAlive)
            assertEquals(1L, finished.count)
            Socket("127.0.0.1", host.getPort()).use { excess ->
                excess.soTimeout = 1500
                assertEquals(-1, excess.getInputStream().read())
            }
            release.countDown()
            assertTrue(recorded.await(2, TimeUnit.SECONDS))
            val trace = traces.single()
            assertEquals("echo", trace.tool)
            assertTrue(trace.deadlineReached)
        } finally { release.countDown(); host.stop() }
    }
}
