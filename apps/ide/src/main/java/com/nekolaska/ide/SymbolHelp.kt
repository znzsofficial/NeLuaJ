package com.nekolaska.ide

import com.nekolaska.editor.LuaBufferTokens
import com.nekolaska.editor.NativeCompletion
import com.nekolaska.editor.JavaDefinition
import com.nekolaska.editor.SourceSnapshot
import java.io.File

/** A read-only projection of the completion engine. Never apply a candidate from a help card. */
internal data class SymbolHelp(val term: String, val rows: List<NativeCompletion.Row>,
                               val excerpt: String? = null, val definition: JavaDefinition? = null) {
    val apiTerm get() = definition?.owner ?: rows.firstOrNull()?.valueType?.takeIf { '.' in it } ?: term.substringAfterLast('.')

    companion object {
        fun reference(term: String, book: HelpBook): SymbolHelp {
            val chapter = term.takeIf { it.isNotBlank() }?.let { book.search(it).firstOrNull() }
            val excerpt = when {
                chapter != null -> chapter.label + "\n" + chapter.excerpt(term)
                term.isBlank() -> "将光标放在变量、类名、方法名或参数上查看提示。"
                else -> "没有找到匹配的签名，可在手册或 Android API 中继续查找。"
            }
            return SymbolHelp(term, emptyList(), excerpt)
        }

        fun lookup(engine: NativeCompletion, root: String, path: String, text: String,
                   at: Int, drafts: Map<File, String>, snapshot: SourceSnapshot = SourceSnapshot(path, 0, text)): SymbolHelp? {
            if (at !in 0..text.length || text.length > LuaBufferTokens.MAX_UNITS) return null
            if (snapshot.path != path || snapshot.source != text) return null
            if (root.isNotEmpty() && path.endsWith(".lua")) {
                engine.api.definition(File(root), snapshot, at, drafts)?.let { hit ->
                    val rows = hit.signatures.take(12).map {
                        NativeCompletion.Row(it.label, "signature", it.detail)
                    }
                    val count = if (hit.signatures.size > rows.size) "共 ${hit.signatures.size} 个签名" else null
                    val summary = listOfNotNull(hit.owner, hit.mismatch, count).joinToString("\n")
                    return SymbolHelp(hit.member, rows, summary, hit)
                }
            }
            val tokens = try { LuaBufferTokens.read(text) } catch (_: RuntimeException) { return null }
            val word = tokens.indexOfFirst { it.kind == "name" && at in it.start..it.end }
            // Query at the opening delimiter for a method name, so existing parentheses
            // don't exclude the exact match as a redundant completion edit.
            val open = if (word >= 0) tokens.getOrNull(word + 1)?.takeIf { it.text == "(" } else null
            val inside = if (word < 0) tokens.firstOrNull { at > it.start && at < it.end } else null
            val offset = open?.end ?: inside?.start ?: at
            val result = engine.query(root, path, text, offset, inspect = open == null, overlays = drafts, snapshot = snapshot)
            val name = tokens.getOrNull(word)?.text
            val rows = result?.rows.orEmpty().asSequence().filter {
                when (it.kind) {
                    "signature" -> open == null || it.label.substringBefore('(') == name
                    "local", "module", "field", "method", "resource" -> it.label.substringBefore('(') == name
                    else -> false
                }
            }.take(12).toList()
            if (rows.isEmpty()) {
                if (open == null) return null
                // A local callable can have a declaration even without a known signature.
                val fallback = engine.query(root, path, text, at, inspect = true, overlays = drafts, snapshot = snapshot)
                    ?: return null
                if (fallback.needsValidation && !fallback.validate(drafts)) return null
                val local = fallback.rows.singleOrNull { it.kind == "local" } ?: return null
                return SymbolHelp(local.label, listOf(local))
            }
            if (result?.needsValidation == true && !result.validate(drafts)) return null
            val first = rows.first()
            val member = first.label.substringBefore('(')
            val owner = if (open != null && word >= 2 && tokens[word - 1].text == "." &&
                tokens[word - 2].kind == "name") tokens[word - 2].text else null
            return SymbolHelp(if (owner == null) member else "$owner.$member", rows)
        }
    }
}
