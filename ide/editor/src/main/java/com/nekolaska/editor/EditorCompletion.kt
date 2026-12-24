package com.nekolaska.editor

import com.nekolaska.editor.JavaCatalog.Member
import com.nekolaska.language.LuaLexer
import com.nekolaska.language.ModernLua
import com.nekolaska.language.TaskApi
import com.nekolaska.rules.JavaSetterRules

/** One buffer revision. Offsets are UTF-16, the caret is relative to the insertion.
 * A signature-only row has no insertion and its active parameter is one-based. */
object EditorCompletion {
    data class Result(val start: Int, val rows: List<Row>, internal val javaBridge: Boolean = false)
    data class Row(val label: String, val detail: String, val insert: String? = null,
                   val caret: Int? = null, val index: Int? = null, val active: String? = null)

    // Bound collection by the input index, independently of the popup's viewport.
    internal const val MAX_CHOICES = 4096

    private val legacyCatalog = JavaCatalog()
    private val platformCatalog = JavaCatalog(NativeCompletionCatalog::platformClass)
    private val objectMethods = setOf("equals", "getClass", "hashCode", "notify", "notifyAll", "toString", "wait")
    private val identifier = Regex("[a-zA-Z_][a-zA-Z_0-9]{0,127}")

    @JvmStatic fun complete(text: String, caret: Int): Result? = complete(text, caret, null)

    internal fun complete(text: String, caret: Int, native: EditorVocabulary?,
                          prepared: SourceSnapshot.Sample? = null,
                          catalog: JavaCatalog = if (native == null) legacyCatalog else platformCatalog,
                          syncUi: Lazy<Boolean>? = null, layout: Boolean = false, imports: ImportedTypes? = null): Result? {
        if (text.length > LuaBufferTokens.MAX_UNITS || caret !in 2..text.length) return null
        return try {
            var start = caret
            while (start > 0 && (text[start - 1].isLetterOrDigit() || text[start - 1] == '_')) start--
            val document = prepared?.origin ?: SourceSnapshot("", 0, text)
            if (start >= 2 && text[start - 1] in ".:") members(text, start, caret, catalog, syncUi,
                prepared ?: document.member(caret, start == caret), imports)
            else TableKeyCompletion.complete(document, start, caret, if (layout) catalog else null, syncUi, imports)
                ?: signatures(document, caret, native, catalog, syncUi)
        } catch (_: RuntimeException) {
            null
        } catch (_: StackOverflowError) {
            null
        }
    }

    // The Java completion parser already understands the legacy import Alias "class" form.
    // Only reorder a validated module header in its private analysis copy. Keep subsequent
    // UTF-16 offsets unchanged, even when the caret leaves the rest of the file incomplete.
    internal fun javaProjection(source: String, result: ModernLua.Result?, document: SourceSnapshot? = null): String {
        val projected = result?.editorText ?: return source
        if ("import" !in source) return projected
        val parsed = result.parsed ?: run {
            val tokens = LuaLexer.tokenize(source)
            var i = 0
            while (i < tokens.size) {
                if (tokens[i].text == ";") { i++; continue }
                if (tokens[i].text != "import") break
                val path = i + if (tokens.getOrNull(i + 1)?.text == "type") 2 else 1
                if (tokens.getOrNull(path)?.kind != "string") break
                i = path + 1
                if (tokens.getOrNull(i)?.text == "as" && tokens.getOrNull(i + 1)?.kind == "name") i += 2
            }
            if (i == 0) return projected
            val stop = tokens[i - 1].end
            val origin = document ?: SourceSnapshot("", 0, source)
            if (stop > origin.source.length || !source.regionMatches(0, origin.source, 0, stop)) return projected
            origin.sample(stop, origin.source.length, "").analysis.parsed ?: return projected
        }
        val copy = StringBuilder(projected)
        val tokens = parsed.tokens
        if (result.parsed == null) for (ref in parsed.typeImports.values) {
            val start = tokens[ref.pathToken - 2].start
            for (i in start until tokens[ref.token].end) if (copy[i] != '\n' && copy[i] != '\r') copy[i] = ' '
            copy[start] = ';'
        }
        for (node in parsed.tree.statements) {
            if (node !is LuaAst.Import) break
            val alias = tokens[node.alias?.start ?: continue]
            val literal = tokens[node.paths.single().start]
            val start = tokens[node.start].start
            val statement = "import " + alias.text + " " + literal.text
            copy.replace(start, alias.end, statement.padEnd(alias.end - start))
        }
        return copy.toString()
    }

    private fun members(text: String, start: Int, caret: Int, catalog: JavaCatalog, syncUi: Lazy<Boolean>?,
                         inputSample: SourceSnapshot.Sample, imports: ImportedTypes?): Result? {
        if (caret - start > 80) return null
        val prefix = text.substring(start, caret)
        val end = inputSample.end
        val sample = inputSample.text
        val isModern = EditorDialect.usesNeLua(sample)
        // At EOF an unfinished enclosing block makes both the field and call probes fail.
        // Try the balanced sample first, retaining the original fallback for complex syntax.
        val colon = text[start - 1] == ':'
        val balanced = if (isModern && prefix.isEmpty()) inputSample.balanced(colon)?.analysis?.takeIf { it.parsed != null } else null
        var modern = balanced ?: if (isModern) inputSample.analysis else null
        // Recover before projecting away annotations: raw Map commas and nullable
        // suffixes are not Lua expressions. A bare row.na also needs a call probe.
        var probeCall = balanced != null && colon
        if (modern != null && modern.parsed == null) {
            val field = if (prefix.isNotEmpty() && !colon) inputSample.balanced(false)?.analysis else null
            if (field?.parsed != null) modern = field
            else if (sample.getOrNull(end) != '(') {
                val recovered = (inputSample.balanced(true) ?: inputSample.recover("()")).analysis
                if (recovered.parsed != null && recovered.editorText.startsWith("()", end)) {
                    modern = recovered
                    probeCall = true
                }
            }
        }
        // Match the full receiver name. "file" and "appfile" share a suffix.
        val namespace = if (modern != null && sample[start - 1] == '.') {
            var first = start - 1
            while (first > 0 && (sample[first - 1].isLetterOrDigit() || sample[first - 1] == '_')) first--
            sample.substring(first, start - 1).takeIf { it in TaskApi.namespaces }
        } else null
        if (modern != null && namespace != null) {
            val call = sample.getOrNull(end) == '('
            val parsed = modern.parsed
            if (parsed != null && TaskApi.isReceiver(parsed, start - namespace.length - 1, namespace)) {
                val rows = mutableListOf<Row>()
                for (item in TaskApi.entries) {
                    if (item.namespace != namespace || !item.member.startsWith(prefix) || call && item.member == prefix) continue
                    val insertion = when {
                        call -> item.member
                        item == TaskApi.COMPAT -> item.signature
                        else -> item.member + "()"
                    }
                    if (!NativeCompletionCatalog.taskVisible(item, syncUi)) continue
                    rows.add(Row(item.signature, item.detail, insertion,
                        if (call || insertion == item.signature) insertion.length else insertion.length - 1))
                }
                return if (rows.isEmpty()) null else Result(start, rows)
            }
        }
        val projection = javaProjection(sample, modern, inputSample.origin)
        val projected = (if (probeCall) projection.removeRange(end, end + 2) else projection).take(sample.length)
        val session = LuaAnalysisSession.read(projected) ?: return null
        val tokens = session.tokens
        val i = tokens.indexOfFirst { it.start == start && it.end == end && it.kind == "name" }
        val safe = modern != null && sample.getOrNull(start - 2) == '?' && sample[start - 1] == '.'
        if (i < 2 || tokens[i - 2].end != start - (if (safe) 2 else 1)) return null
        val call = tokens.getOrNull(i + 1)?.text == "("
        // A colon in an unfinished local initializer requires a call in the analysis copy.
        val addCall = !call && text[start - 1] == ':'
        val input = if (addCall) LuaCompletionSyntax.pendingCall(tokens, i) else tokens
        val snapshot = LuaCompletionSyntax.parse(input, text.substring(caret).isBlank(), end)
        val parsed = snapshot.tokens
        val scopes = snapshot.scopes
        if (!scopes.field(i)) return null
        // Recover the same enclosing blocks as the lexical scope query. Only append
        // at EOF: argument ranges must still address the original UTF-16 text.
        if (modern != null && modern.parsed == null && end == sample.length && snapshot.missing.isNotEmpty()) {
            val suffix = snapshot.missing.joinToString(" ") { it.expected }
            val recovered = inputSample.recover((if (addCall) "()" else "") + "\n" + suffix).analysis
            if (recovered.parsed != null) modern = recovered
        }
        if (modern != null && imports != null) modern = imports.bind(modern)
        val fields = modern?.semanticModel?.fieldsAt(start)
        val fallback = if (fields?.authoritative != true) {
            val docs = if (modern == null) session.docs else LuaDocTypes(projected, tokens, modern.annotations, modern.shapes, modern.patternTypes)
            LuaTableCompletion(parsed, scopes, docs, modern).complete(i - 2, prefix, start, colon, call, safe)
        } else null
        if (fields != null) {
            val rows = fields.labels().mapNotNull { (name, type) ->
                if (!identifier.matches(name) || !name.startsWith(prefix, true)) return@mapNotNull null
                val method = type == "function"
                if (!method && (call || text[start - 1] == ':')) return@mapNotNull null
                val insert = if (method && !call) "$name()" else name
                if (insert == prefix) return@mapNotNull null
                Row(if (method) "$name()" else name, type, insert, if (method && !call) name.length + 1 else name.length)
            }
            if (rows.isNotEmpty()) {
                val extra = fallback?.rows.orEmpty().filter { it.label.removeSuffix("()") !in fields.types }
                return Result(start, rows + extra)
            }
            if (fields.authoritative) return null
        }
        if (fallback != null) return fallback
        val target = LuaJavaReceiver(parsed, scopes, catalog, syncUi, modern).resolve(i - 2) ?: return null
        val candidates = catalog.members(target.name, target.static)
        val getters = if (!target.static && !call && !colon && syncUi?.value == true)
            catalog.getters(target.name) else null
        return javaMembers(candidates, prefix, start, call, colon, getters)
    }

    // Both constructor receivers and layout IDs use the same public Java signatures.
    // A listener alias is valid only for a single, unambiguous interface setter.
    private val properties = mapOf(
        "text" to "文字（CharSequence）", "hint" to "提示文字（CharSequence）",
        "enabled" to "是否启用（Boolean）", "checked" to "是否选中（Boolean）"
    )

    private fun propertyRows(candidates: List<Member>, prefix: String, getters: Map<String, Member>): List<Row> {
        val names = candidates.mapTo(hashSetOf()) { it.name }
        val setters = candidates.filter { it.name.startsWith("set") && it.name.length > 3 &&
            it.parameters?.size == 1 && !it.varargs }.groupBy { it.name }
        val rows = setters.mapNotNull { (name, methods) ->
            val listener = methods.singleOrNull { it.listenerSetter }
            val key = JavaSetterRules.propertyKey(name, listener != null) ?: return@mapNotNull null
            if (key == prefix || !key.startsWith(prefix, true) || key in names || !identifier.matches(key))
                return@mapNotNull null
            val detail = if (listener != null) {
                if (JavaSetterRules.setterName(key) in names) return@mapNotNull null
                if (prefix.isEmpty() && key != "onClick" && key != "onLongClick") return@mapNotNull null
                when (key) {
                    "onClick" -> "function(view) 或 async function(view)，异步事件可 await，nil 解绑"
                    "onLongClick" -> "同步 function(view)，返回 Boolean，nil 解绑"
                    else -> shortType(listener.parameters!!.single()) + "，多方法接口用表，nil 解绑"
                }
            } else properties[key] ?: run {
                // Keep the empty-prefix list compact. Only suggest additional readable
                // properties when a getter and a matching setter prove the same type.
                if (prefix.isEmpty()) return@mapNotNull null
                val getter = getters[key] ?: return@mapNotNull null
                if (methods.none { it.parameters?.single() == getter.type }) return@mapNotNull null
                shortType(getter.type) + "　" + getter.name + " / " + name
            }
            Row(key, detail, key, key.length)
        }
        if (prefix.isEmpty()) return rows
        val offered = rows.mapTo(hashSetOf()) { it.label }
        return rows + getters.mapNotNull { (key, method) ->
            if (key == prefix || key in offered || !key.startsWith(prefix, true) || !identifier.matches(key) ||
                LuaAstParser.reserved(key)) return@mapNotNull null
            Row(key, shortType(method.type) + "　读取：" + method.name + "()", key, key.length)
        }
    }

    internal fun javaMembers(candidates: List<Member>, prefix: String, start: Int, call: Boolean,
                             colon: Boolean, getters: Map<String, Member>? = null): Result? {
        val rows = mutableListOf<Row>()
        if (getters != null && !call && !colon) rows.addAll(propertyRows(candidates, prefix, getters))
        val ranked = candidates.asSequence().filter {
            it.name.startsWith(prefix, ignoreCase = true) && identifier.matches(it.name)
        }.sortedBy {
            when {
                it.name == prefix -> 0
                it.name.equals(prefix, ignoreCase = true) -> 1
                prefix.isEmpty() && it.name in objectMethods -> 4
                it.name.startsWith(prefix) -> 2
                else -> 3
            }
        }
        for (m in ranked) {
            if (rows.size >= MAX_CHOICES) break
            val field = m.parameters == null
            if (field && (call || colon)) continue
            val insert = if (field || call) m.name else m.name + "()"
            if (insert == prefix) continue
            rows.add(row(m, null).copy(insert = insert,
                caret = if (!call && !m.parameters.isNullOrEmpty()) insert.length - 1 else insert.length))
        }
        return if (rows.isEmpty()) null else Result(start, rows)
    }

    private fun signatures(document: SourceSnapshot, caret: Int, native: EditorVocabulary?,
                           catalog: JavaCatalog, syncUi: Lazy<Boolean>?): Result? {
        val text = document.source
        val modern = if (EditorDialect.usesNeLua(text)) document.analysis else null
        val session = LuaAnalysisSession.read(javaProjection(text, modern, document)) ?: return null
        val tokens = session.tokens
        val last = tokens.indexOfLast { it.start < caret }
        if (last < 1 || tokens[last].end > caret ||
            text.substring(tokens[last].end, caret).any { !it.isWhitespace() }) return null
        val snapshot = LuaCompletionSyntax.parse(tokens, text.substring(caret).isBlank(), caret)
        val parsed = snapshot.tokens
        val scopes = snapshot.scopes
        // Use the innermost open expression. Do not treat a comma in a nested table,
        // function body or subscript as another argument to the outer Java call.
        val open = (last downTo 0).firstOrNull { (scopes.functionEnd(it) ?: -1) > last } ?: return null
        if (open < 1 || tokens[open].text != "(" || tokens[open - 1].kind != "name") return null
        val receiver = LuaJavaReceiver(parsed, scopes, catalog, syncUi, modern)
        if (native != null && parsed[open - 1].text == "xTask" && receiver.hostGlobal(open - 1)) {
            val arg = LuaSignatureHints(parsed, scopes, receiver, open, last, 0).active
            val rows = NativeCompletionCatalog.legacyTaskHints(arg)
            return if (rows.isEmpty()) null else Result(caret, rows)
        }
        if (modern != null && parsed[open - 1].text == "loadlayout" &&
            receiver.hostGlobal(open - 1) && syncUi?.value == true) {
            val arg = LuaSignatureHints(parsed, scopes, receiver, open, last, 0).active
            val rows = NativeCompletionCatalog.hints("ui", "loadlayout", arg, true, syncUi)
            return if (rows.isEmpty()) null else Result(caret, rows)
        }
        if (native != null && open >= 3 && tokens[open - 2].text == ".") {
            val owner = tokens[open - 3].text
            val method = tokens[open - 1].text
            if ((owner in NativeCompletionCatalog.signatures || owner in TaskApi.namespaces) &&
                native.safeReceiver(parsed, open - 3, scopes)) {
                val arg = LuaSignatureHints(parsed, scopes, receiver, open, last, 0).active
                val worker = modern != null && owner == "Task" && method == "request" &&
                    open + 2 <= last && tokens[open + 1].literal == "worker" && tokens[open + 2].text == ","
                val hints = if (worker) NativeCompletionCatalog.workerHints(arg)
                    else NativeCompletionCatalog.hints(owner, method, arg, modern != null, syncUi)
                if (hints.isNotEmpty()) return Result(caret, hints, javaBridge = owner == "java")
            }
        }
        val instance = receiver.newInstanceClass(open)
        val entries = if (instance != null) catalog.constructors(instance)
            else receiver.calls.at(open)?.entries ?: return null
        val hints = LuaSignatureHints(parsed, scopes, receiver, open, last, if (instance == null) 0 else 1)
        return javaSignatures(entries, hints, scopes.functionEnd(open) == open + 1, caret)
    }

    internal fun javaSignatures(entries: List<Member>, hints: LuaSignatureHints, empty: Boolean, caret: Int): Result? {
        val arg = hints.active
        if (arg == 0) return null
        val visible = hints.rank(entries).filter { m ->
            val params = m.parameters ?: return@filter false
            if (params.isEmpty()) empty else arg <= params.size || m.varargs
        }.take(MAX_CHOICES)
        val rows = signatureRows(visible, arg)
        return if (rows.isEmpty()) null else Result(caret, rows)
    }

    internal fun signatureRows(entries: List<Member>, argument: Int? = null): List<Row> {
        fun active(m: Member) = argument?.let { minOf(it, m.parameters?.size ?: 0) }
        val short = entries.map { row(it, active(it)) }
        val counts = short.groupingBy { it.label }.eachCount()
        return short.mapIndexed { i, item ->
            if (counts.getValue(item.label) == 1) item
            else row(entries[i], active(entries[i]), qualified = true)
        }
    }

    internal fun row(member: Member, active: Int?, qualified: Boolean = false): Row {
        val types = member.parameters?.mapIndexed { i, type ->
            val short = shortType(type, qualified)
            if (member.varargs && i == member.parameters.lastIndex) short.removeSuffix("[]") + "..." else short
        }
        val label = member.name + (types?.joinToString(", ", "(", ")") ?: "")
        val type = shortType(member.type, qualified)
        return if (types != null && active != null && active > 0)
            Row(label, "$type　$active/${types.size}", index = active, active = types[active - 1])
        else Row(label, type)
    }

    private fun shortType(type: String, qualified: Boolean = false): String {
        if (!type.startsWith("[")) return if (qualified) type else type.substringAfterLast('.').substringAfterLast('$')
        val component = when (val raw = type.drop(1)) {
            "B" -> "byte"; "C" -> "char"; "D" -> "double"; "F" -> "float"
            "I" -> "int"; "J" -> "long"; "S" -> "short"; "Z" -> "boolean"
            else -> shortType(raw.removePrefix("L").removeSuffix(";"), qualified)
        }
        return "$component[]"
    }
}
