package com.nekolaska.editor

import com.androlua.layout.LayoutSource
import com.androlua.layout.LayoutSource.Token
import com.nekolaska.editor.JavaCatalog.Member
import org.luaj.LuaTable
import org.luaj.LuaValue

/** Java bridge hints for a single Lua buffer. Only the catalog survives a query. */
object LuaJavaCompletion {
    private val catalog = JavaCatalog()
    private const val MAX_CHOICES = 12
    private val identifier = Regex("[a-zA-Z_][a-zA-Z_0-9]{0,127}")

    @JvmStatic fun complete(text: String, caret: Int): LuaValue {
        if (text.length > 128 * 1024 || caret !in 2..text.length) return LuaValue.NIL
        return try {
            var start = caret
            while (start > 0 && (text[start - 1].isLetterOrDigit() || text[start - 1] == '_')) start--
            if (start >= 2 && text[start - 1] in ".:") members(text, start, caret)
            else signatures(text, caret)
        } catch (_: RuntimeException) {
            LuaValue.NIL
        } catch (_: StackOverflowError) {
            LuaValue.NIL
        }
    }

    private fun members(text: String, start: Int, caret: Int): LuaValue {
        if (caret - start > 80) return LuaValue.NIL
        val prefix = text.substring(start, caret)
        val end = if (prefix.isEmpty()) caret + 1 else caret
        val sample = if (prefix.isEmpty()) text.replaceRange(caret, caret, "_") else text
        val tokens = LayoutSource.sourceTokens(sample)
        if (tokens.size > 12000) return LuaValue.NIL
        val i = tokens.indexOfFirst { it.start == start && it.end == end && it.kind == "name" }
        if (i < 2 || tokens[i - 2].end != start - 1) return LuaValue.NIL
        val call = tokens.getOrNull(i + 1)?.text == "("
        // A colon in an unfinished local initializer requires a call in the analysis copy.
        val parsed = if (!call && text[start - 1] == ':')
            LayoutSource.sourceTokens(sample.replaceRange(end, end, "()")) else tokens
        val scopes = LuaScopes(parsed)
        if (!scopes.field(i)) return LuaValue.NIL
        LuaLocalValues(parsed, scopes).complete(i - 2, prefix, start, text[start - 1] == ':', call)
            ?.let { return it }
        val target = LuaJavaReceiver(parsed, scopes, catalog).resolve(i - 2) ?: return LuaValue.NIL
        val candidates = catalog.members(target.name, target.static)
        val list = result(start)
        for (sameCase in listOf(true, false)) {
            for (m in candidates) {
                if (!m.name.startsWith(prefix, ignoreCase = true) || m.name.startsWith(prefix) != sameCase ||
                    !identifier.matches(m.name)) continue
                val field = m.parameters == null
                if (field && (call || text[start - 1] == ':')) continue
                val insert = if (field || call) m.name else m.name + "()"
                if (insert == prefix) continue
                val row = row(m, null)
                row.set("insert", insert)
                row.set("caret", if (!call && !m.parameters.isNullOrEmpty()) insert.length - 1 else insert.length)
                list.set(list.length() + 1, row)
                if (list.length() == MAX_CHOICES) return list
            }
        }
        return if (list.length() > 0) list else LuaValue.NIL
    }

    private fun signatures(text: String, caret: Int): LuaValue {
        val tokens = LayoutSource.sourceTokens(text)
        if (tokens.size > 12000) return LuaValue.NIL
        val last = tokens.indexOfLast { it.start < caret }
        if (last < 1 || tokens[last].end > caret ||
            text.substring(tokens[last].end, caret).any { !it.isWhitespace() }) return LuaValue.NIL
        // Close only unfinished calls at EOF. Leave malformed blocks and tables unresolved.
        val missing = tokens.count { it.text == "(" } - tokens.count { it.text == ")" }
        val parsed = when {
            missing == 0 -> tokens
            missing in 1..8 && text.substring(caret).isBlank() ->
                LayoutSource.sourceTokens(text + ")".repeat(missing))
            else -> return LuaValue.NIL
        }
        val scopes = LuaScopes(parsed)
        // Use the innermost open expression. Do not treat a comma in a nested table,
        // function body or subscript as another argument to the outer Java call.
        val open = (last downTo 0).firstOrNull { (scopes.functionEnd(it) ?: -1) > last } ?: return LuaValue.NIL
        if (open < 1 || tokens[open].text != "(" || tokens[open - 1].kind != "name") return LuaValue.NIL
        val receiver = LuaJavaReceiver(parsed, scopes, catalog)
        val instance = receiver.newInstanceClass(open)
        val entries = if (instance != null) {
            catalog.constructors(instance)
        } else if (scopes.field(open - 1)) {
            if (open < 3) return LuaValue.NIL
            val target = receiver.resolve(open - 3) ?: return LuaValue.NIL
            catalog.members(target.name, target.static).filter { it.name == tokens[open - 1].text }
        } else {
            val target = receiver.resolve(open - 1) ?: return LuaValue.NIL
            if (!target.static) return LuaValue.NIL
            catalog.constructors(target.name)
        }
        val commas = (open + 1..last).count {
            tokens[it].text == "," && scopes.depth[it] == scopes.depth[open] + 1
        }
        val arg = if (instance == null) commas + 1 else commas
        if (arg == 0) return LuaValue.NIL
        val list = result(caret)
        for (m in entries) {
            val params = m.parameters ?: continue
            if (params.isEmpty()) {
                if (scopes.functionEnd(open) != open + 1) continue
            } else if (arg > params.size && !m.varargs) continue
            list.set(list.length() + 1, row(m, minOf(arg, params.size)))
            if (list.length() == MAX_CHOICES) break
        }
        return if (list.length() > 0) list else LuaValue.NIL
    }

    internal fun result(start: Int) = LuaTable().apply {
        set("java", LuaValue.TRUE)
        set("start", start)
    }

    private fun row(member: Member, active: Int?) = LuaTable().apply {
        val types = member.parameters?.mapIndexed { i, type ->
            val short = shortType(type)
            if (member.varargs && i == member.parameters.lastIndex) short.removeSuffix("[]") + "..." else short
        }
        set("label", member.name + (types?.joinToString(", ", "(", ")") ?: ""))
        val type = shortType(member.type)
        if (types != null && active != null && active > 0) {
            set("index", active)
            set("active", types[active - 1])
            set("detail", "$type · $active/${types.size}")
        } else set("detail", type)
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
