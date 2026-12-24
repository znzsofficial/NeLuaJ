package com.nekolaska.mcp.server

import com.androlua.SandboxExecution
import com.nekolaska.layout.LayoutTools
import org.json.JSONArray
import org.json.JSONObject
import org.luaj.LuaTable

// The caller bounds the authorized read and supplies its relative path and whole-file version.
internal const val MAX_MCP_CHECK_BYTES = 128 * 1024

private const val MAX_DIAGNOSTICS = 100
private const val MAX_DIAGNOSTIC_CHARS = 500
private val compilerLocation = Regex("""^(?:(?:agent_sandbox|layout_check):)?([0-9]+):\s*""")
private val layoutLocationFields = listOf("line", "column")
private val layoutTextFields = listOf("nodePath", "id", "property", "expected", "suggestion")

internal fun checkProjectSyntax(path: String, version: String, source: String): JSONObject {
    val error = SandboxExecution.checkSyntax(source)
    val diagnostics = JSONArray()
    if (error != null) {
        diagnostics.put(JSONObject().put("code", "SYNTAX_ERROR").put("severity", "error")
            .putCompilerError("message", error, "Cannot compile Lua source"))
    }
    return checkReport(path, version, error != null, error == null, diagnostics)
}

internal fun checkProjectLayout(path: String, version: String, source: String, parent: String): JSONObject {
    val report = LayoutTools.checkSource(source, path, parent)
    val entries = report.rawget("diagnostics").checktable()
    val size = entries.rawlen()
    val truncated = report.rawget("truncated").checkboolean() || size > MAX_DIAGNOSTICS
    val diagnostics = JSONArray()
    for (index in 1..minOf(size, MAX_DIAGNOSTICS)) {
        diagnostics.put(layoutDiagnostic(entries.rawget(index).checktable()))
    }
    return checkReport(path, version, report.rawget("hasErrors").checkboolean(),
        report.rawget("complete").checkboolean() && !truncated, diagnostics)
        .put("nodesChecked", report.rawget("nodesChecked").checkint())
        .put("errors", report.rawget("errors").checkint())
        .put("unknowns", report.rawget("unknowns").checkint())
        .put("truncated", truncated)
}

private fun checkReport(path: String, version: String, hasErrors: Boolean, complete: Boolean, diagnostics: JSONArray) =
    JSONObject().put("path", path).put("version", version).put("hasErrors", hasErrors)
        .put("complete", complete).put("diagnostics", diagnostics)

private fun layoutDiagnostic(entry: LuaTable): JSONObject {
    val code = entry.rawget("code").checkjstring()
    val diagnostic = JSONObject().put("code", code).put("severity", entry.rawget("severity").checkjstring())
    for (key in layoutLocationFields) {
        val value = entry.rawget(key)
        if (!value.isnil()) diagnostic.put(key, value.checkint())
    }
    for (key in layoutTextFields) {
        val value = entry.rawget(key)
        if (!value.isnil()) diagnostic.put(key, value.checkjstring().boundedDiagnosticText())
    }
    val actual = entry.rawget("actual").checkjstring()
    return if (code == "SOURCE_ERROR") diagnostic.putCompilerError("actual", actual, "Cannot parse layout source")
    else diagnostic.put("actual", actual.boundedDiagnosticText())
}

private fun JSONObject.putCompilerError(key: String, error: String, fallback: String): JSONObject {
    // LuaJ++ emits either "line: ..." or "chunk:line: ..." for errors in the source.
    // Other exception text may contain internal details; use a fixed message for it.
    val location = compilerLocation.find(error) ?: return put(key, fallback)
    location.groupValues[1].toIntOrNull()?.let { put("line", it) }
    return put(key, error.substring(location.range.last + 1).boundedDiagnosticText())
}

private fun String.boundedDiagnosticText(): String {
    if (length <= MAX_DIAGNOSTIC_CHARS) return this
    val end = MAX_DIAGNOSTIC_CHARS - 1
    val safeEnd = if (this[end - 1].isHighSurrogate()) end - 1 else end
    return substring(0, safeEnd) + "…"
}
