package com.nekolaska.mcp.server

import com.nekolaska.io.FileMutationEngine
import com.nekolaska.io.FileMutationFailure
import org.json.JSONArray
import org.json.JSONObject
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Paths
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** Protocol-independent, bounded project tools. All writes delegate to the shared Lua facade. */
class McpProjectBackend(
    private val project: McpProjectRegistry,
    private val storageDir: String,
    private val mutate: (String, JSONObject, () -> Boolean) -> JSONObject,
    private val document: (String) -> String,
    private val record: (String, Boolean) -> Unit = { _, _ -> }
) : McpProtocolAdapter.Backend {
    private companion object {
        const val MAX_BATCH_FILES = 8
        const val MAX_BATCH_PAYLOAD_BYTES = 256 * 1024
        val READ_FORMATS = listOf("text", "base64", "both")
    }

    private val files = project.fileBackend(storageDir)
    private val inFlight = ConcurrentHashMap<Any, AtomicBoolean>()
    private val cancellation = ThreadLocal<AtomicBoolean>()

    override fun cancel(requestId: Any) { inFlight[requestId]?.set(true) }

    override fun callWithRequestId(requestId: Any, name: String, args: JSONObject): JSONObject {
        val cancelled = AtomicBoolean(false)
        if (inFlight.putIfAbsent(requestId, cancelled) != null) return result(JSONObject().put("error", "Duplicate in-flight JSON-RPC id"), true)
        cancellation.set(cancelled)
        return try { call(name, args) } finally {
            cancellation.remove()
            inFlight.remove(requestId, cancelled)
        }
    }
    private val docs = linkedMapOf(
        "neluaj://docs/agent" to "res/doc/agent_docs.md",
        "neluaj://docs/layout" to "res/doc/layout_ai.md"
    )
    private val writes = linkedMapOf(
        "create_file" to "create_file", "apply_patch" to "apply_patch",
        "replace_in_file" to "replace_in_file", "append_file" to "append_file",
        "create_directory" to "create_folder", "rename_path" to "rename_file",
        "delete_path" to "delete_path", "undo_file_change" to "undo", "redo_file_change" to "redo"
    )

    override fun tools(): JSONArray {
        val tools = JSONArray()
        fun addSchema(name: String, description: String, schema: JSONObject, write: Boolean = false) {
            tools.put(JSONObject().put("name", name).put("description", description)
                .put("inputSchema", schema)
                .put("annotations", JSONObject().put("readOnlyHint", !write).put("destructiveHint", write)
                    .put("openWorldHint", false)))
        }
        fun add(name: String, description: String, fields: Map<String, String>, required: List<String>, write: Boolean = false) =
            addSchema(name, description, inputSchema(fields, required), write)
        val handle = mapOf("projectHandle" to "string")
        val path = handle + mapOf("path" to "string")
        add("server_info", "Connection capabilities; call project_info to obtain the explicitly authorized project handle.", emptyMap(), emptyList())
        add("project_info", "Get this connection's authorized project and opaque projectHandle.", emptyMap(), emptyList())
        add("list_files", "List one directory, with bounded offset pagination. Paths are project-relative.", path + mapOf("offset" to "integer", "limit" to "integer"), listOf("projectHandle"))
        addSchema("read_file", "Read one path and its whole-file SHA-256 version. Use format=text or an inclusive line range for compact UTF-8 reads, or format=base64 for binary. Missing paths return a version for conditional creation.", readSchema(withHandle = true))
        val batch = inputSchema(handle + ("files" to "array"), listOf("projectHandle", "files"))
        batch.getJSONObject("properties").getJSONObject("files").put("minItems", 1).put("maxItems", MAX_BATCH_FILES)
            .put("items", readSchema(withHandle = false))
        addSchema("read_files", "Read up to $MAX_BATCH_FILES files or line ranges in one call. Defaults to compact UTF-8 text; use format=base64 for binary. Each entry returns its whole-file version or an error.", batch)
        add("search_files", "Literal filename search. Set content=true for matching source lines and snippets. Paths are paginated; scan and hit truncation are reported separately.", path + mapOf("query" to "string", "content" to "boolean", "offset" to "integer", "limit" to "integer"), listOf("projectHandle", "query"))
        add("check_lua_syntax", "Compile a project Lua source file with the LuaJ++ syntax checker without executing it. Returns diagnostics and the checked whole-file version.", path, listOf("projectHandle", "path"))
        add("layout_check", "Check literal Lua layout tables without evaluating code or loading dependencies. Optional parent names the root's parent widget. complete=false means some checks could not be made statically.", path + ("parent" to "string"), listOf("projectHandle", "path"))
        add("get_transaction", "Query a durable transaction result for this project.", handle + mapOf("transactionId" to "string"), listOf("projectHandle", "transactionId"))
        add("get_history", "Read current undo/redo head IDs for conditional history operations.", handle, listOf("projectHandle"))
        if (project.writable) for (name in writes.keys) {
            var fields = path + mapOf("requestId" to "string", "expectedVersion" to "string")
            val required = mutableListOf("projectHandle", "requestId", "path", "expectedVersion")
            when (name) {
                "create_file", "append_file" -> { fields += "content" to "string"; required += "content" }
                "apply_patch" -> { fields += "patch" to "string"; required += "patch" }
                "replace_in_file" -> { fields += mapOf("old" to "string", "new" to "string", "count" to "integer"); required += listOf("old", "new") }
                "rename_path" -> { fields += mapOf("new_path" to "string", "expectedTargetVersion" to "string"); required += listOf("new_path", "expectedTargetVersion") }
                "undo_file_change", "redo_file_change" -> {
                    fields = handle + mapOf("requestId" to "string", "expectedHead" to "string")
                    required.clear(); required += listOf("projectHandle", "requestId", "expectedHead")
                }
            }
            add(name, "Version-checked project mutation. Reuse requestId only for the identical request; query transaction after disconnect. Changes share IDE undo history.", fields, required, true)
        }
        return tools
    }

    override fun call(name: String, args: JSONObject): JSONObject {
        val response = try {
            project.requireActive()
            val catalog = tools()
            val tool = (0 until catalog.length()).asSequence().map(catalog::getJSONObject).firstOrNull { it.getString("name") == name }
                ?: error("Unknown or unauthorized tool: $name")
            val schema = tool.getJSONObject("inputSchema")
            validate(args, schema)
            if (name !in listOf("server_info", "project_info")) project.authorize(args.getString("projectHandle"), name in writes)
            val data = when (name) {
                "server_info" -> JSONObject().put("name", "NeLuaJ+").put("protocolVersion", "2025-11-25")
                    .put("transport", "streamable-http").put("writable", project.writable)
                "project_info" -> JSONObject().put("projectHandle", project.handle).put("name", Paths.get(project.projectRoot).fileName.toString())
                    .put("writable", project.writable).put("pathMode", "project-relative")
                "list_files" -> list(args)
                "read_file" -> read(args)
                "read_files" -> readBatch(args.getJSONArray("files"), schema.getJSONObject("properties").getJSONObject("files").getJSONObject("items"))
                "search_files" -> search(args)
                "check_lua_syntax", "layout_check" -> checkSource(name, args)
                "get_transaction" -> {
                    val result = files.getResult(storageDir, args.getString("transactionId"))
                    if (result == "null") JSONObject().put("found", false)
                    else JSONObject(result)
                }
                "get_history" -> JSONObject().put("undo", jsonOrNull(files.peek(storageDir, "undo")))
                    .put("redo", jsonOrNull(files.peek(storageDir, "redo")))
                else -> {
                    val copy = JSONObject(args.toString()).apply { remove("projectHandle") }
                    if (copy.has("path")) project.resolve(copy.getString("path"))
                    if (copy.has("new_path")) project.resolve(copy.getString("new_path"))
                    // The facade resolves relative paths and owns validation, snapshots and publication.
                    val cancelled = cancellation.get()
                    mutate(writes.getValue(name), copy) { cancelled?.get() == true }
                }
            }
            if (name !in writes) {
                project.requireActive()
                requireNotCancelled()
            }
            val failed = when (name) {
                "read_file" -> data.has("error")
                "check_lua_syntax", "layout_check" -> data.getBoolean("hasErrors")
                else -> data.has("outcome") && data.optString("outcome") !in listOf("committed", "unchanged")
            }
            result(data, failed)
        } catch (e: Exception) {
            result(JSONObject().put("error", errorDetails(e)), true)
        }
        record(name, !response.optBoolean("isError"))
        return response
    }

    private fun inputSchema(fields: Map<String, String>, required: List<String>): JSONObject {
        val properties = JSONObject()
        fields.forEach { (key, type) -> properties.put(key, JSONObject().put("type", type)) }
        return JSONObject().put("type", "object").put("properties", properties)
            .put("required", JSONArray(required)).put("additionalProperties", false)
    }

    private fun readSchema(withHandle: Boolean): JSONObject {
        val fields = linkedMapOf("path" to "string", "format" to "string", "startLine" to "integer", "endLine" to "integer")
        if (withHandle) fields["projectHandle"] = "string"
        val required = if (withHandle) listOf("projectHandle", "path") else listOf("path")
        val schema = inputSchema(fields, required)
        val properties = schema.getJSONObject("properties")
        properties.getJSONObject("format").put("enum", JSONArray(READ_FORMATS))
        properties.getJSONObject("startLine").put("minimum", 1).put("description", "First line, inclusive. Defaults to 1.")
        properties.getJSONObject("endLine").put("minimum", 1).put("description", "Last line, inclusive. Defaults to EOF.")
        return schema
    }

    private fun validate(args: JSONObject, schema: JSONObject) {
        val required = schema.getJSONArray("required")
        for (i in 0 until required.length()) require(args.has(required.getString(i)) && !args.isNull(required.getString(i))) { "Missing ${required.getString(i)}" }
        val props = schema.getJSONObject("properties")
        for (key in args.keys()) {
            require(props.has(key)) { "Unknown argument: $key" }
            val value = args.get(key)
            require(when (props.getJSONObject(key).getString("type")) {
                "string" -> value is String
                "boolean" -> value is Boolean
                "integer" -> value is Number && value.toDouble() == value.toLong().toDouble()
                "array" -> value is JSONArray
                else -> false
            }) { "Invalid argument type: $key" }
        }
    }

    private fun read(args: JSONObject, batch: Boolean = false): JSONObject {
        val range = args.has("startLine") || args.has("endLine")
        val format = args.optString("format", if (range || batch) "text" else "both")
        require(format in READ_FORMATS) { "format must be text, base64, or both" }
        require(!range || format == "text") { "Line ranges require format=text" }
        val start = args.optLong("startLine", 1)
        val end = args.optLong("endLine", Int.MAX_VALUE.toLong())
        require(start in 1..Int.MAX_VALUE.toLong() && end in start..Int.MAX_VALUE.toLong()) {
            "Line numbers must be positive integers and endLine must be at least startLine"
        }
        requireNotCancelled()
        val absolute = project.resolve(args.getString("path"))
        val observed = files.inspect(absolute, allowDirectory = !range && !batch)
        val data = JSONObject().put("path", project.relative(absolute)).put("kind", observed.kind).put("version", observed.version)
        val bytes = observed.bytes ?: return data.apply {
            if (range || batch) put("error", errorDetails(FileMutationFailure("NOT_FOUND", "File not found")))
        }
        if (format != "text") data.put("contentBase64", Base64.getEncoder().encodeToString(bytes))
        if (format != "base64") {
            val text = FileMutationEngine.decodeUtf8(bytes)
            if (text == null && format == "text") throw FileMutationFailure("NOT_UTF8", "File is not valid UTF-8; use format=base64 without a line range")
            if (text != null) {
                if (range) putLineRange(data, text, start.toInt(), end.toInt())
                else data.put("text", text)
            }
        }
        return data
    }

    private fun putLineRange(data: JSONObject, text: String, startLine: Int, endLine: Int) {
        var lineCount = 0
        var first = 0
        var last = 0
        forEachMcpLine(text) { line, start, _, next ->
            lineCount = line
            if (line == startLine) first = start
            if (line in startLine..endLine) last = next
        }
        val hasLines = startLine <= lineCount
        data.put("text", if (hasLines) text.substring(first, last) else "")
            .put("startLine", if (hasLines) startLine else JSONObject.NULL)
            .put("endLine", if (hasLines) minOf(endLine, lineCount) else JSONObject.NULL)
            .put("lineCount", lineCount)
    }

    private fun readBatch(requests: JSONArray, itemSchema: JSONObject): JSONObject {
        require(requests.length() in 1..MAX_BATCH_FILES) { "files must contain 1..$MAX_BATCH_FILES requests" }
        val items = JSONArray()
        var remaining = MAX_BATCH_PAYLOAD_BYTES
        var truncated = false
        for (i in 0 until requests.length()) {
            requireNotCancelled()
            project.requireActive()
            val request = requests.optJSONObject(i)
            val item = try {
                requireNotNull(request) { "Each file request must be an object" }
                validate(request, itemSchema)
                read(request, batch = true)
            } catch (e: Exception) {
                if (e is FileMutationFailure && (e.code == "SCOPE_REVOKED" || e.code == "CANCELLED")) throw e
                batchError(request, e)
            }
            if (item.has("error")) {
                items.put(item)
                continue
            }
            val bytes = item.toString().toByteArray(Charsets.UTF_8).size
            if (bytes > remaining) {
                truncated = true
                items.put(batchError(request, FileMutationFailure("RESPONSE_LIMIT", "Batch response budget exceeded; request a smaller line range or read the file separately")))
            } else {
                remaining -= bytes
                items.put(item)
            }
        }
        return JSONObject().put("files", items).put("truncated", truncated)
    }

    private fun checkSource(name: String, args: JSONObject): JSONObject {
        requireNotCancelled()
        val absolute = project.resolve(args.getString("path"))
        val observed = try {
            files.inspect(absolute, maxBytes = MAX_MCP_CHECK_BYTES, allowDirectory = false)
        } catch (e: FileMutationFailure) {
            if (e.code != "SNAPSHOT_LIMIT") throw e
            throw FileMutationFailure("SOURCE_LIMIT", "Lua source exceeds ${MAX_MCP_CHECK_BYTES / 1024} KiB")
        }
        val bytes = observed.bytes ?: throw FileMutationFailure("NOT_FOUND", "File not found")
        val source = FileMutationEngine.decodeUtf8(bytes) ?: throw FileMutationFailure("NOT_UTF8", "Lua source must be valid UTF-8")
        val path = project.relative(absolute)
        requireNotCancelled()
        return if (name == "layout_check") checkProjectLayout(path, observed.version, source, args.optString("parent", ""))
        else checkProjectSyntax(path, observed.version, source)
    }

    private fun batchError(request: JSONObject?, failure: Exception): JSONObject = JSONObject()
        .put("path", (request?.opt("path") as? String)?.takeIf { it.length <= 4096 } ?: JSONObject.NULL)
        .put("error", errorDetails(failure).apply { put("message", getString("message").take(512)) })

    private fun errorDetails(failure: Exception): JSONObject = JSONObject()
        .put("code", if (failure is FileMutationFailure) failure.code else "REQUEST_REJECTED")
        .put("message", failure.message ?: "Request rejected")

    private fun requireNotCancelled() {
        if (cancellation.get()?.get() == true || Thread.currentThread().isInterrupted) {
            throw FileMutationFailure("CANCELLED", "Request cancelled")
        }
    }

    private fun page(args: JSONObject): Pair<Int, Int> {
        val offset = args.optLong("offset", 0)
        val limit = args.optLong("limit", 100)
        require(offset in 0..2000 && limit in 1..200) { "offset must be 0..2000 and limit 1..200" }
        return offset.toInt() to limit.toInt()
    }

    private fun list(args: JSONObject): JSONObject {
        val path = project.resolve(args.optString("path", ""), true)
        require(Files.isDirectory(path, NOFOLLOW_LINKS)) { "Directory required" }
        val (offset, limit) = page(args)
        val entries = Files.newDirectoryStream(path).use { it.asSequence().take(2001).toList() }
        require(entries.size <= 2000) { "Directory exceeds 2000-entry listing limit" }
        val sorted = entries.sortedBy { it.fileName.toString() }
        val items = JSONArray()
        sorted.drop(offset).take(limit).forEach {
            items.put(JSONObject().put("path", project.relative(it)).put("kind", when {
                Files.isSymbolicLink(it) -> "unsupported"
                Files.isDirectory(it, NOFOLLOW_LINKS) -> "dir"
                Files.isRegularFile(it, NOFOLLOW_LINKS) -> "file"
                else -> "unsupported"
            }))
        }
        return JSONObject().put("entries", items).put("nextOffset", if (offset + limit < sorted.size) offset + limit else JSONObject.NULL)
    }

    private fun search(args: JSONObject): JSONObject {
        val query = args.getString("query")
        require(query.isNotEmpty() && query.length <= 1024) { "query must contain 1..1024 characters" }
        val root = project.resolve(args.optString("path", ""), true)
        val (offset, limit) = page(args)
        return searchProject(project, root, query, args.optBoolean("content"), offset, limit, ::requireNotCancelled)
    }

    override fun resources(): JSONArray = JSONArray().apply {
        docs.forEach { (uri, _) -> put(JSONObject().put("uri", uri).put("name", uri.substringAfterLast('/')).put("mimeType", "text/markdown")) }
    }

    override fun readResource(uri: String): JSONObject {
        project.requireActive()
        val asset = docs[uri] ?: error("Unknown resource")
        return JSONObject().put("contents", JSONArray().put(JSONObject().put("uri", uri).put("mimeType", "text/markdown").put("text", document(asset))))
    }

    private fun jsonOrNull(value: String): Any = if (value == "null") JSONObject.NULL else JSONObject(value)
    private fun result(data: JSONObject, error: Boolean) = JSONObject().put("isError", error).put("structuredContent", data)
        .put("content", JSONArray().put(JSONObject().put("type", "text").put("text", data.toString())))
}
