package com.nekolaska.mcp.server

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import java.util.Base64

/** User-started process-local connection session. No Activity is retained by the listener. */
object McpRuntime {
    private data class Session(val registry: McpProjectRegistry, val mutations: McpMutationHost,
        val server: McpServerHost, val credential: String, val agentRoot: String, val context: Context,
        val requireToken: Boolean)
    @Volatile private var session: Session? = null
    @Volatile private var lastError: String? = null
    private val recent = ArrayDeque<JSONObject>()

    @JvmOverloads
    @Synchronized fun start(context: Context, projectRoot: String, agentRoot: String, writable: Boolean, requireToken: Boolean = true): String {
        if (session != null) return status()
        val authorization = try {
            McpProjectRegistry(java.nio.file.Paths.get(projectRoot).normalize().toString(), writable)
        } catch (error: Exception) {
            lastError = error.message ?: "Unable to authorize MCP project"
            return status()
        }
        return startSession(context, authorization, agentRoot, requireToken)
    }

    private fun startSession(context: Context, authorization: McpProjectRegistry, agentRoot: String, requireToken: Boolean): String {
        var mutations: McpMutationHost? = null
        return try {
            check(authorization.isActive()) { "MCP project authorization revoked" }
            val app = context.applicationContext
            mutations = McpMutationHost(app, authorization, agentRoot)
            val host = mutations
            val credential = if (requireToken) newToken() else ""
            val backend = McpProjectBackend(authorization, host.storageDir, { name, args, cancelled -> host.execute(name, args, cancelled) },
                { path -> app.assets.open(path).bufferedReader(Charsets.UTF_8).use { it.readText() } })
            val server = McpServerHost(credential, backend, requireToken = requireToken, recordToolReply = ::record)
            server.start()
            session = Session(authorization, host, server, credential, agentRoot, app, requireToken)
            lastError = null
            status()
        } catch (e: Exception) {
            authorization.revoke()
            mutations?.close()
            lastError = e.message ?: "Unable to start MCP server"
            status()
        }
    }

    @Synchronized fun stop() {
        val previous = session
        session = null
        previous?.registry?.revoke()
        previous?.server?.stop()
        previous?.mutations?.close()
    }

    /** Returns whether the stopped authorization was revoked, or null for a stale panel. */
    @Synchronized fun stopIfCurrent(expectedActivation: String): Boolean? {
        val current = session?.takeIf { it.registry.handle == expectedActivation } ?: return null
        val revoked = !current.registry.isActive()
        stop()
        return revoked
    }

    fun status(): String {
        val current = session
        return JSONObject().put("running", current?.server?.isRunning() == true)
            .put("activationId", current?.registry?.handle.orEmpty())
            .put("authorizationRevoked", current != null && !current.registry.isActive())
            .put("projectRoot", current?.registry?.projectRoot ?: "")
            .put("writable", current?.registry?.writable ?: false)
            .put("requireToken", current?.requireToken ?: true)
            .put("port", current?.server?.getPort() ?: 8765)
            .put("endpoint", "http://127.0.0.1:${current?.server?.getPort() ?: 8765}/mcp")
            .put("recent", synchronized(recent) { JSONArray(recent.map { JSONObject(it.toString()) }) })
            .apply { lastError?.let { put("error", it) } }.toString()
    }

    fun token(): String = session?.takeIf { it.registry.isActive() }?.credential.orEmpty()

    @Synchronized fun rotateToken(): String {
        val old = session ?: return status()
        if (!old.requireToken) return status()
        val authorization = old.registry.renewAuthorization() ?: return status()
        stop()
        return startSession(old.context, authorization, old.agentRoot, old.requireToken)
    }

    @Synchronized fun rotateTokenIfCurrent(expectedActivation: String): String {
        if (session?.registry?.handle != expectedActivation) return status()
        return rotateToken()
    }

    fun connectionValue(expectedActivation: String, token: Boolean): String {
        val current = session?.takeIf { it.registry.handle == expectedActivation && it.registry.isActive() }
            ?: return ""
        return if (token) current.credential else configuration(current)
    }

    fun configuration(): String = configuration(session)

    private fun configuration(current: Session?): String {
        check(current?.registry?.isActive() != false) { "MCP project authorization revoked" }
        return JSONObject().put("\$schema", "https://opencode.ai/config.json")
            .put("mcp", JSONObject().put("servers", JSONObject().put("neluaj", JSONObject()
                .put("type", "remote").put("url", "http://127.0.0.1:8765/mcp").put("protocol", "legacy")
                .put("oauth", false).apply {
                    if (current?.requireToken != false) put("headers", JSONObject().put("Authorization", "Bearer {env:NELUAJ_MCP_TOKEN}"))
                }))).toString(2)
    }

    private fun record(reply: McpServerHost.ToolReply) = synchronized(recent) {
        recent.addFirst(JSONObject().put("tool", reply.tool).put("success", reply.success).put("time", System.currentTimeMillis())
            .put("traceId", reply.traceId).put("httpStatus", reply.httpStatus).put("errorCode", reply.errorCode)
            .put("deadlineReached", reply.deadlineReached))
        while (recent.size > 20) recent.removeLast()
    }

    private fun newToken(): String = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also { SecureRandom().nextBytes(it) })
}
