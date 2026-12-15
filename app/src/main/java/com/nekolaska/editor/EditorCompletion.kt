package com.nekolaska.editor

import com.nekolaska.editor.JavaCatalog.Member
import com.nekolaska.language.NeLuaSource
import com.nekolaska.language.LuaLexer
import com.nekolaska.language.ModernLua
import com.nekolaska.language.TaskApi

/** One buffer revision. Offsets are UTF-16, the caret is relative to the insertion.
 * A signature-only row has no insertion and its active parameter is one-based. */
object EditorCompletion {
    data class Result(val start: Int, val rows: List<Row>)
    data class Row(val label: String, val detail: String, val insert: String? = null,
                   val caret: Int? = null, val index: Int? = null, val active: String? = null)

    internal const val MAX_CHOICES = 12

    private val catalog = JavaCatalog()
    private val identifier = Regex("[a-zA-Z_][a-zA-Z_0-9]{0,127}")

    @JvmStatic fun complete(text: String, caret: Int): Result? {
        if (text.length > LuaBufferTokens.MAX_UNITS || caret !in 2..text.length) return null
        return try {
            var start = caret
            while (start > 0 && (text[start - 1].isLetterOrDigit() || text[start - 1] == '_')) start--
            if (start >= 2 && text[start - 1] in ".:") members(text, start, caret)
            else signatures(text, caret)
        } catch (_: RuntimeException) {
            null
        } catch (_: StackOverflowError) {
            null
        }
    }

    // The Java completion parser already understands the legacy import Alias "class" form.
    // Only reorder a validated module header in its private analysis copy. Keep subsequent
    // UTF-16 offsets unchanged, even when the caret leaves the rest of the file incomplete.
    private fun javaProjection(source: String, result: ModernLua.Result?): String {
        val projected = result?.editorText ?: return source
        if ("import" !in source) return projected
        val parsed = result.parsed ?: run {
            val tokens = LuaLexer.tokenize(source)
            var i = 0
            while (i < tokens.size) {
                if (tokens[i].text == ";") { i++; continue }
                if (tokens[i].text != "import" || tokens.getOrNull(i + 1)?.kind != "string") break
                i += 2
                if (tokens.getOrNull(i)?.text == "as" && tokens.getOrNull(i + 1)?.kind == "name") i += 2
            }
            if (i == 0) return projected
            ModernLua.analyze(source.substring(0, tokens[i - 1].end)).parsed ?: return projected
        }
        val copy = StringBuilder(projected)
        val tokens = parsed.tokens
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

    private fun members(text: String, start: Int, caret: Int): Result? {
        if (caret - start > 80) return null
        val prefix = text.substring(start, caret)
        val end = if (prefix.isEmpty()) caret + 1 else caret
        val sample = if (prefix.isEmpty()) text.replaceRange(caret, caret, "_") else text
        val modern = if (NeLuaSource.enabled(sample)) NeLuaSource.analyze(sample) else null
        if (modern != null && start >= 5 && sample.regionMatches(start - 5, "Task.", 0, 5)) {
            // A partial member by itself is not a valid statement. Complete only
            // that call in the analysis copy and keep all declaration offsets.
            val call = sample.getOrNull(end) == '('
            val parsed = modern.parsed ?: if (!call)
                NeLuaSource.analyze(sample.replaceRange(end, end, "()")).parsed else null
            if (parsed != null && TaskApi.isReceiver(parsed, start - 5)) {
                val rows = mutableListOf<Row>()
                for (item in TaskApi.entries) {
                    if (!item.member.startsWith(prefix) || call && item.member == prefix) continue
                    val insertion = when {
                        call -> item.member
                        item == TaskApi.COMPAT -> item.signature
                        else -> item.member + "()"
                    }
                    rows.add(Row(item.signature, item.detail, insertion,
                        if (call || insertion == item.signature) insertion.length else insertion.length - 1))
                }
                return if (rows.isEmpty()) null else Result(start, rows)
            }
        }
        val projected = javaProjection(sample, modern)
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
        val docs = if (modern == null) session.docs else LuaDocTypes(projected, tokens, modern.annotations, modern.shapes, modern.patternTypes)
        LuaTableCompletion(parsed, scopes, docs).complete(i - 2, prefix, start, text[start - 1] == ':', call, safe)
            ?.let { return it }
        val target = LuaJavaReceiver(parsed, scopes, catalog).resolve(i - 2) ?: return null
        val candidates = catalog.members(target.name, target.static)
        val rows = mutableListOf<Row>()
        for (sameCase in listOf(true, false)) {
            for (m in candidates) {
                if (!m.name.startsWith(prefix, ignoreCase = true) || m.name.startsWith(prefix) != sameCase ||
                    !identifier.matches(m.name)) continue
                val field = m.parameters == null
                if (field && (call || text[start - 1] == ':')) continue
                val insert = if (field || call) m.name else m.name + "()"
                if (insert == prefix) continue
                rows.add(row(m, null).copy(insert = insert,
                    caret = if (!call && !m.parameters.isNullOrEmpty()) insert.length - 1 else insert.length))
                if (rows.size == MAX_CHOICES) return Result(start, rows)
            }
        }
        return if (rows.isEmpty()) null else Result(start, rows)
    }

    private fun signatures(text: String, caret: Int): Result? {
        val modern = if (NeLuaSource.enabled(text)) NeLuaSource.analyze(text) else null
        val session = LuaAnalysisSession.read(javaProjection(text, modern)) ?: return null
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
        val receiver = LuaJavaReceiver(parsed, scopes, catalog)
        val instance = receiver.newInstanceClass(open)
        val entries = if (instance != null) {
            catalog.constructors(instance)
        } else if (scopes.field(open - 1)) {
            if (open < 3) return null
            val target = receiver.resolve(open - 3) ?: return null
            catalog.members(target.name, target.static).filter { it.name == tokens[open - 1].text }
        } else {
            val target = receiver.resolve(open - 1) ?: return null
            if (!target.static) return null
            catalog.constructors(target.name)
        }
        val hints = LuaSignatureHints(parsed, scopes, receiver, open, last, if (instance == null) 0 else 1)
        val arg = hints.active
        if (arg == 0) return null
        val rows = mutableListOf<Row>()
        for (m in hints.rank(entries)) {
            val params = m.parameters ?: continue
            if (params.isEmpty()) {
                if (scopes.functionEnd(open) != open + 1) continue
            } else if (arg > params.size && !m.varargs) continue
            rows.add(row(m, minOf(arg, params.size)))
            if (rows.size == MAX_CHOICES) break
        }
        return if (rows.isEmpty()) null else Result(caret, rows)
    }

    private fun row(member: Member, active: Int?): Row {
        val types = member.parameters?.mapIndexed { i, type ->
            val short = shortType(type)
            if (member.varargs && i == member.parameters.lastIndex) short.removeSuffix("[]") + "..." else short
        }
        val label = member.name + (types?.joinToString(", ", "(", ")") ?: "")
        val type = shortType(member.type)
        return if (types != null && active != null && active > 0)
            Row(label, "$type · $active/${types.size}", index = active, active = types[active - 1])
        else Row(label, type)
    }

    private fun shortType(type: String): String {
        if (!type.startsWith("[")) return type.substringAfterLast('.').substringAfterLast('$')
        val component = when (val raw = type.drop(1)) {
            "B" -> "byte"; "C" -> "char"; "D" -> "double"; "F" -> "float"
            "I" -> "int"; "J" -> "long"; "S" -> "short"; "Z" -> "boolean"
            else -> shortType(raw.removePrefix("L").removeSuffix(";"))
        }
        return "$component[]"
    }
}
