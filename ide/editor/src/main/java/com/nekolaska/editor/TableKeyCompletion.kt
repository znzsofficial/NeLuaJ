package com.nekolaska.editor

import com.nekolaska.language.LuaToken
import com.nekolaska.language.LuaTypeHints
import com.nekolaska.language.TableKeys
import com.nekolaska.language.TaskApi

/** A private parse with one placeholder field. Never publish the synthetic AST or its offsets. */
internal object TableKeyCompletion {
    fun complete(document: SourceSnapshot, start: Int, caret: Int, catalog: JavaCatalog?, syncUi: Lazy<Boolean>?,
                 imports: ImportedTypes? = null): EditorCompletion.Result? {
        val text = document.source
        if (caret - start > 80 || text.length >= LuaBufferTokens.MAX_UNITS - 10) return null
        var before = start - 1
        while (before >= 0 && text[before].isWhitespace()) before--
        if (before < 0 || text[before] !in "{,;") return null
        val modern = EditorDialect.usesNeLua(text)
        if (!modern && "---@type" !in text) return null
        var after = caret
        while (after < text.length && text[after].isWhitespace()) after++
        val next = text.getOrNull(after)
        if (next != null && next !in "},;=") return null
        val assigned = next == '='
        var probe = document.sample(start, caret, if (assigned) "_" else "_=nil", if (next == null) "\n}" else "")
        if (modern && next == null && "request" in text && probe.analysis.parsed == null) probe = probe.append(")")
        val sample = probe.text
        val tokens: List<LuaToken>
        val result = if (modern) probe.analysis else null
        val index: LuaAstIndex
        val hints: LuaTypeHints
        if (result != null) {
            val ast = result.parsed ?: return null
            tokens = ast.tokens
            index = ast.index
            hints = LuaTypeHints(sample, tokens, result.annotations, imports?.bind(result)?.shapes ?: result.shapes)
        } else {
            val session = LuaAnalysisSession.read(sample) ?: return null
            tokens = session.tokens
            index = session.syntax?.takeUnless { it.incomplete }?.index ?: return null
            hints = LuaTypeHints(sample, tokens)
        }
        val hole = tokens.indexOfFirst { it.start == start && it.text == "_" }
        if (hole < 0) return null
        val prefix = text.substring(start, caret)
        val extras = mutableListOf<EditorCompletion.Row>()
        var fields = result?.parsed?.let { parsed ->
            LayoutAssistance.missing(parsed, hole, catalog) { type, value, used ->
                if (catalog == null || syncUi?.value != true) return@missing
                for (item in LayoutMembers.suggestions(type, catalog)) {
                    if (item.name in used || !item.name.startsWith(prefix, true)) continue
                    if (assigned && (item.name == prefix || !item.accepts(value, tokens[value.start]))) continue
                    val insert = when {
                        assigned -> item.name
                        item.event -> "${item.name} = ${item.insertValue}"
                        else -> "${item.name} = "
                    }
                    val cursor = if (!assigned && item.event) insert.indexOf(')') + 2 else insert.length
                    extras.add(EditorCompletion.Row(item.name, item.detail, insert, cursor))
                }
            }
        }
        index.visit { node ->
            if (node is LuaAst.Call && hole in node.start until node.stop && result?.parsed != null) {
                val table = HttpRequestOptions.table(node, tokens) ?: return@visit
                val options = HttpRequestOptions.missing(table, tokens, hole) ?: return@visit
                if (TaskApi.isReceiver(requireNotNull(result.parsed), tokens[node.start].start, "http"))
                    fields = options
            }
            if (node is LuaAst.Local && hole in node.start until node.stop) {
                val name = node.names.singleOrNull() ?: return@visit
                val type = hints.typeOf(name.start) ?: return@visit
                val table = node.values.singleOrNull() as? LuaAst.Table ?: return@visit
                fields = missing(table, type, tokens, hints, hole, 0)
            }
        }
        val rows = fields?.asSequence()?.filter { (key, _) ->
            key.startsWith(prefix, ignoreCase = true) && (!assigned || key != prefix)
        }?.take(EditorCompletion.MAX_CHOICES)?.map { (key, type) ->
            val insert = if (assigned) key else "$key = "
            EditorCompletion.Row(key, type, insert, insert.length)
        }?.toList().orEmpty()
        return if (rows.isEmpty() && extras.isEmpty()) null else EditorCompletion.Result(start, rows + extras)
    }

    private fun missing(table: LuaAst.Table, type: String, tokens: List<LuaToken>, hints: LuaTypeHints,
                        hole: Int, depth: Int): Map<String, String>? {
        if (depth > 4 || hole !in table.start until table.stop) return null
        val schema = hints.fields(type.removeSuffix("?")) ?: return null
        val seen = hashSetOf<String>()
        var target = false
        var nested: Map<String, String>? = null
        for (field in table.fields) {
            if (field.key?.start == hole && !field.computed) {
                target = true
                continue
            }
            val key = TableKeys.name(field, tokens) ?: return null
            if (!seen.add(key)) return null
            val child = field.value as? LuaAst.Table ?: continue
            if (hole in child.start until child.stop)
                nested = missing(child, schema[key] ?: return null, tokens, hints, hole, depth + 1)
        }
        return if (target) schema.filterKeys { it !in seen } else nested
    }
}
