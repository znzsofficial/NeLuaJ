package com.nekolaska.editor

import com.nekolaska.layout.LayoutSource.Token
import com.nekolaska.layout.ViewMethod
import java.io.File

/** Resolve one layout module only after proving the receiver and its population site. */
internal object LayoutViewHints {
    class Binding(val spec: String, val java: Boolean, val root: Boolean, val alias: Boolean)
    fun possible(text: String) = ("inflate" in text || "loadlayout" in text || "screen" in text) && "require" in text
    private val methods = ViewMethod.values().associateBy { it.name }
    private val receiverChecks = EditorVocabulary()
    fun query(root: File, current: File, text: String, start: Int, caret: Int,
              drafts: Map<File, String>, catalog: JavaCatalog,
              project: Lazy<ProjectJavaHints>, inputSample: SourceSnapshot.Sample,
              symbol: NativeCompletion.Row? = null): ProjectArgumentHints.Choices? {
        if (!LuaDefinitions.consistent(current, text, drafts)) return null
        val member = text.getOrNull(start - 1) == '.'
        if (member && (caret - start > 64 || text.getOrNull(caret)?.let { it == '_' || it.isLetterOrDigit() } == true))
            return null
        if (!member && "loadlayout" !in text && "screen" !in text &&
            methods.keys.none { text.indexOf(it) in 0 until caret }) return null
        return try {
            val end = inputSample.end
            val sample = inputSample.text
            val projection = when {
                symbol != null -> inputSample.analysis
                member -> inputSample.balanced(call = true)?.analysis
                else -> null
            }
            val raw = LuaBufferTokens.read(projection?.takeIf { it.parsed != null }?.editorText?.take(sample.length) ?: sample)
            val last = raw.indexOfLast { it.start < end }
            if (last < 2 || raw[last].end > end || sample.substring(raw[last].end, end).any { !it.isWhitespace() })
                return null
            if (member && (raw[last].kind != "name" || raw[last].start != start || raw[last].end != end ||
                        raw[last - 1].text != ".")) return null
            // A partially typed method on its own line is not yet a Lua statement.
            // Keep later assignments visible to the scope analysis when completing it.
            val next = raw.getOrNull(last + 1)
            val standalone = member && last >= 2 && (last == 2 || raw[last - 3].line < raw[last - 2].line) &&
                next != null && (next.text == "end" || next.line > raw[last].line && next.kind == "name")
            val input = if (member && (end == sample.length || standalone)) LuaCompletionSyntax.pendingCall(raw, last) else raw
            val syntax = LuaCompletionSyntax.parse(input, sample.substring(end).isBlank(), end)
            val tokens = syntax.tokens
            val scopes = syntax.scopes
            val lastName = if (symbol != null) last else if (member) last else {
                val open = (last downTo 0).firstOrNull { (scopes.functionEnd(it) ?: -1) > last } ?: return null
                if (open < 3 || tokens[open].text != "(" || tokens[open - 1].kind != "name") return null
                open - 1
            }
            val method = symbol == null && lastName >= 4 && tokens[lastName - 3].text == "."
            val receiver = if (symbol != null) last else lastName - if (method) 4 else 2
            if (tokens[receiver].kind != "name" || scopes.field(receiver) ||
                symbol == null && tokens[lastName - 1].text != ".")
                return null
            val callback = if (!method) callbackSource(tokens, scopes, receiver) else null
            if (symbol != null && callback == null) return null
            val binding = module(tokens, scopes, callback ?: receiver) ?: return null
            if (callback != null && (!binding.java || !project.value.syncUi ||
                    binding.root != (tokens[callback + 3].text == "="))) return null
            if (binding.alias && !project.value.syncUi) return null
            if (binding.root && method || !member && !method && !binding.root && callback == null) return null
            if (!member && !binding.java && (tokens[lastName].text !in methods ||
                (lastName + 2..last).any { tokens[it].text == "," && scopes.depthAt(it) == scopes.depthAt(lastName + 1) + 1 }))
                return null
            val spec = binding.spec
            if (!LuaDefinitions.inProject(root.path, current.path)) return null
            val file = LuaDefinitions.moduleFile(root, current, spec) ?: return null
            val source = LuaDefinitions.read(file, overlays = drafts) ?: return null
            val nodes = LayoutEdits.parse(source.text, null, catalog).nodes
            // A class returned by a layout module carries the imported type,
            // including subclasses that only exist in a larger Runtime profile.
            if (nodes.any { it.widget?.let { type -> !catalog.allowsWidget(type.name) } == true })
                return null
            val rows = if (!method && !binding.root && callback == null) {
                val prefix = text.substring(start, caret)
                nodes.mapNotNull { node ->
                    val id = node.id ?: return@mapNotNull null
                    if (LuaAstParser.reserved(id) || !id.startsWith(prefix, true) || id == prefix) return@mapNotNull null
                    val type = if (binding.java) node.widget?.name ?: node.kind.viewClassName() else node.kind.name
                    NativeCompletion.Row(id, "field", type + "　" + spec, valueType = type,
                        line = node.line, replacement = NativeCompletion.Replacement(start, caret, id, start + id.length))
                }
            } else {
                val node = if (binding.root) nodes.first() else
                    nodes.singleOrNull { it.id == tokens[callback?.plus(2) ?: (lastName - 2)].text } ?: return null
                val prefix = if (member) text.substring(start, caret) else tokens[lastName].text
                val call = tokens.getOrNull(lastName + 1)?.let { it.text == "(" && it.end > it.start } == true
                if (binding.java) {
                    val type = node.widget?.name ?: if (binding.root) node.kind.rootClassName() else node.kind.viewClassName()
                    if (symbol != null) {
                        val typed = NativeCompletion.Row(symbol.label, symbol.kind, symbol.detail, valueType = type,
                            source = symbol.source, line = symbol.line, role = symbol.role, action = symbol.action)
                        val link = LuaModuleChain.Link(spec, file, source.version)
                        return ProjectArgumentHints.Choices(listOf(typed)) {
                            project.value.validate?.invoke(it) != false && LuaModuleChain.valid(root, current, listOf(link), it)
                        }
                    }
                    val entries = catalog.members(type, false)
                    val result = if (member) EditorCompletion.javaMembers(entries, prefix, start, call, false,
                        getters = if (project.value.syncUi && !call) catalog.getters(type) else null)
                    else {
                        val open = lastName + 1
                        val hints = LuaSignatureHints(tokens, scopes, LuaJavaReceiver(tokens, scopes, catalog), open, last, 0)
                        EditorCompletion.javaSignatures(entries.filter { it.name == prefix }, hints,
                            scopes.functionEnd(open) == open + 1, caret)
                    }
                    result?.rows.orEmpty().map { row ->
                        val edit = row.insert?.let {
                            NativeCompletion.Replacement(start, inputSample.originalOffset(end), it, start + (row.caret ?: it.length))
                        }
                        val kind = if (!member) "signature" else if ('(' in row.label) "method" else "field"
                        NativeCompletion.Row(row.label, kind,
                            "$type　${row.detail}", row.index, row.active, replacement = edit)
                    }
                } else methods.values.filter { it.allowed(node.kind) }.mapNotNull { api ->
                    val detail = node.kind.name + "　" + api.detail
                    if (!member) {
                        if (api.name != prefix || api.arity() == 0 && last > lastName + 1) return@mapNotNull null
                        val parameter = api.signature.substringAfter('(').dropLast(1).ifEmpty { null }
                        NativeCompletion.Row(api.signature, "signature", detail, parameter?.let { 1 }, parameter)
                    } else {
                        if (!api.name.startsWith(prefix, true)) return@mapNotNull null
                        val insert = if (call) api.name else api.name + "()"
                        if (insert == prefix) return@mapNotNull null
                        val after = start + insert.length - if (!call && api.arity() > 0) 1 else 0
                        NativeCompletion.Row(api.signature, "method", detail,
                            replacement = NativeCompletion.Replacement(start, caret, insert, after))
                    }
                }
            }
            if (rows.isEmpty()) return null
            val links = listOf(LuaModuleChain.Link(spec, file, source.version))
            val validate = if (project.isInitialized()) project.value.validate else null
            ProjectArgumentHints.Choices(rows) {
                validate?.invoke(it) != false && LuaModuleChain.valid(root, current, links, it)
            }
        } catch (_: Exception) { null }
    }

    /** Follow the first callback parameter back to the exact View receiving the listener. */
    private fun callbackSource(tokens: List<Token>, scopes: LuaScopes, use: Int): Int? {
        val arg = scopes.binding(use) ?: use.takeIf { scopes.stable(it) && tokens[it].kind == "name" } ?: return null
        fun at(i: Int) = tokens.getOrNull(i)?.text
        if (at(arg - 1) != "(" || at(arg - 2) != "function" || at(arg + 1) !in setOf(")", ",")) return null
        val eq = arg - if (at(arg - 3) == "async") 4 else 3
        if (at(eq) != "=" || at(eq - 1) !in setOf("onClick", "onLongClick") || at(eq - 2) != ".") return null
        val receiver = if (at(eq - 4) == ".") eq - 5 else eq - 3
        if (receiver < 0 || tokens[receiver].kind != "name" || scopes.field(receiver)) return null
        return receiver
    }

    /** Caller supplies the token index of a use, not a spelling or declaration. */
    fun module(tokens: List<Token>, scopes: LuaScopes, receiver: Int): Binding? {
        if (receiver !in tokens.indices || scopes.field(receiver)) return null
        val chunk = LuaChunk(tokens, scopes)
        fun at(i: Int) = tokens.getOrNull(i)?.text
        val target = chunk.binding(receiver) ?: return null
        val rhs = target + if (at(target + 1) == ",") 4 else 2
        if (at(rhs) == "screen" && at(rhs + 1) == "." && at(rhs + 2) == "show") {
            if (at(target - 1) != "local" || at(rhs - 1) != "=" || !scopes.stable(target) ||
                !receiverChecks.safeReceiver(tokens, rhs, scopes)) return null
            val open = rhs + 3
            if (at(open) !in setOf("(", "{")) return null
            val close = scopes.functionEnd(open) ?: return null
            if (scopes.valueEnd(rhs) != close + 1 || at(close + 1) == ",") return null
            // A positional layout or an options table with a single literal layout key.
            val table = if (at(open) == "{") open else open + 1
            val arg = if (at(table) == "{") {
                val end = scopes.functionEnd(table) ?: return null
                if (table != open && end != close - 1) return null
                var p = table + 1
                var found: Int? = null
                while (p < end) {
                    if (at(p) !in setOf("layout", "title", "toolbar", "back") || at(p + 1) != "=") return null
                    if (at(p) == "layout") {
                        if (found != null) return null
                        found = p + 2
                    }
                    p = scopes.valueEnd(p + 2)
                    if (p == end) break
                    if (p > end || at(p) !in setOf(",", ";")) return null
                    p++
                }
                found ?: return null
            } else open + 1
            return resolve(tokens, scopes, chunk, arg, target, close, java = true, root = false, alias = true)
        }
        val output = at(target + 2) == "{"
        // Anchor offsets at the function name for both loadlayout and ui.loadlayout.
        val fn = if (output) {
            val arg = (target + 4 until receiver).firstOrNull { scopes.declaration(it) == target } ?: return null
            arg - 4
        } else target + if (at(target + 2) == "loadlayout") 2 else 4
        val java = at(fn) == "loadlayout"
        val root = java && !output
        val alias = java && at(fn - 1) != "."
        val start = if (alias) fn else fn - 2
        val close = fn + if (java) 5 else 3
        if (!java && (output || at(fn) != "inflate") || at(fn + 1) != "(" || at(close) != ")" ||
            scopes.valueEnd(start) != close + 1) return null
        if (alias) {
            if (!LuaJavaReceiver(tokens, scopes).hostGlobal(start)) return null
        } else if (at(start) != "ui" || at(start + 1) != "." ||
            !receiverChecks.safeReceiver(tokens, start, scopes)) return null
        val result = start - 2
        val assigned = at(result - 1) == "local" && at(result + 1) == "="
        if (!output && (!assigned || result != target) || assigned && !scopes.stable(result)) return null
        val views = if (!java) target else {
            val id = chunk.binding(fn + 4) ?: return null
            if (at(fn + 3) != "," || !root && id != target || at(id - 1) != "local" ||
                at(id + 1) != "=" || at(id + 2) != "{" || at(id + 3) != "}" ||
                scopes.valueEnd(id + 2) != id + 4) return null
            val statement = when {
                assigned -> result
                at(start - 4) == "activity" && at(start - 3) == "." &&
                    at(start - 2) == "setContentView" && at(start - 1) == "(" && at(close + 1) == ")" &&
                    LuaJavaReceiver(tokens, scopes).hostGlobal(start - 4) -> start - 4
                else -> start
            }
            if (!scopes.directStatement(id, statement) ||
                !assigned && statement != id + 4 && at(statement - 1) != ";") return null
            id
        }
        return resolve(tokens, scopes, chunk, fn + 2, views, close, java, root, alias,
            if (java) fn + 4 else null)
    }

    private fun resolve(tokens: List<Token>, scopes: LuaScopes, chunk: LuaChunk, arg: Int,
                        views: Int, close: Int, java: Boolean, root: Boolean, alias: Boolean,
                        output: Int? = null): Binding? {
        fun at(i: Int) = tokens.getOrNull(i)?.text
        val direct = at(arg) == "require"
        val layout = if (direct) null else chunk.binding(arg) ?: return null
        if (layout != null && (!scopes.stable(layout) || at(layout - 1) != "local" ||
            at(layout + 1) != "=" || scopes.valueEnd(arg) != arg + 1)) return null
        val call = layout?.plus(2) ?: arg
        val spec = LuaDefinitions.moduleAt(tokens, call, chunk) ?: return null
        val path = spec.replace('.', '/')
        if (!path.startsWith("res/layout/") ||
            scopes.valueEnd(call) != call + (if (at(call + 1) == "(") 4 else 2)) return null
        for (i in tokens.indices) {
            // require() caches tables. A second path to the layout can mutate it.
            if (i != call && at(i) == "require" &&
                LuaDefinitions.moduleAt(tokens, i, chunk, allowSuffix = true)?.replace('.', '/') == path)
                return null
            when (scopes.declaration(i)) {
                layout -> if (i != layout && i != arg) return null
                views -> if (i != views && i != output &&
                    (i <= close || at(i + 1) != "." || at(i - 1) == "function" ||
                    scopes.assignmentAt(i + 3) || scopes.possibleAssignmentComma(i + 3) || at(i + 3) == "[" ||
                    !java && at(i + 3) == "." && (scopes.assignmentAt(i + 5) || scopes.possibleAssignmentComma(i + 5))))
                    return null
            }
        }
        return Binding(spec, java, root, alias)
    }
}
