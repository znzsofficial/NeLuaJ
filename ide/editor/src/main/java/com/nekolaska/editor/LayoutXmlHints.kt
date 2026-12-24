package com.nekolaska.editor

import com.nekolaska.language.RunSnapshot
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CancellationException

/** Suggest only for unambiguous, fully qualified archive classes with a matching styleable. */
internal object LayoutXmlHints {
    private const val AUTO = "http://schemas.android.com/apk/res-auto"
    private data class Frame(val tag: String, val prefixes: Set<String>)
    private data class Site(val widget: String, val prefix: String, val present: Set<String>,
                            val start: Int, val end: Int, val assigned: Boolean)

    fun query(root: String, path: String, text: String, caret: Int, inspect: Boolean,
              revision: Long, overlays: Map<File, String>): NativeCompletion.Result? {
        if (caret !in 1..text.length || text.length > 128 * 1024 || Thread.currentThread().isInterrupted ||
            !LuaDefinitions.consistent(File(path), text, overlays)) return null
        val site = Scanner(text, caret).scan() ?: return null
        val project = File(root)
        val file = File(path)
        return try {
            if (!layout(project, file)) return null
            val index = LibraryCache.load(project) ?: return null
            val attrs = LibraryCache.attributes(project, index, site.widget) ?: return null
            val typed = text.substring(site.start, caret)
            val rows = attrs.mapNotNull { (key, format) ->
                val attr = site.prefix + ":" + key
                if (key in site.present || !(attr.startsWith(typed, true) || key.startsWith(typed, true)))
                    return@mapNotNull null
                val insert = if (site.assigned) attr else "$attr=\"\""
                NativeCompletion.Row(attr, "field",
                    listOf(format, site.widget.substringAfterLast('.'), "AAR").filter(String::isNotBlank).joinToString("　"),
                    replacement = NativeCompletion.Replacement(site.start, site.end, insert,
                        site.start + insert.length - if (site.assigned) 0 else 1))
            }
            if (rows.isEmpty()) return null
            NativeCompletion.Result(path, text, caret, revision, rows, {
                layout(project, file) && LibraryCache.validate(project, index)
            }, tapReplacement = inspect)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null }
    }

    private fun layout(root: File, file: File): Boolean {
        val base = root.toPath()
        val path = file.toPath()
        if (!root.isAbsolute || base.normalize() != base || path.normalize() != path || !path.startsWith(base)) return false
        val relative = file.relativeTo(root).invariantSeparatorsPath
        return relative.substringBeforeLast('/').substringBefore('-') == "res/layout" &&
            RunSnapshot.androidResource(relative) && file.extension == "xml" && file.isFile &&
            !Files.isSymbolicLink(base) && generateSequence(path) { it.parent }
                .takeWhile { it != base }.none(Files::isSymbolicLink) &&
            base.toRealPath().resolve(base.relativize(path)) == path.toRealPath()
    }

    /** A draft may end mid-attribute. Track namespace scope without resolving XML entities. */
    private class Scanner(val text: String, val caret: Int) {
        var i = 0
        val stack = mutableListOf<Frame>()
        fun space() { while (i < text.length && text[i].isWhitespace()) i++ }
        fun name(): String {
            val start = i
            while (i < text.length && (text[i].isLetterOrDigit() || text[i] in "_:.-")) i++
            return text.substring(start, i)
        }

        fun scan(): Site? {
            while (i < caret) {
                val open = text.indexOf('<', i)
                if (open < 0 || open >= caret || Thread.currentThread().isInterrupted) return null
                i = open + 1
                val delimiter = when {
                    text.startsWith("!--", i) -> "-->"
                    text.startsWith("![CDATA[", i) -> "]]>"
                    text.startsWith("?", i) -> "?>"
                    text.startsWith("!", i) -> return null
                    else -> null
                }
                if (delimiter != null) {
                    val end = text.indexOf(delimiter, i)
                    if (end < 0) return null
                    i = end + delimiter.length
                    continue
                }
                if (text.getOrNull(i) == '/') {
                    i++
                    if (stack.isEmpty() || stack.removeAt(stack.lastIndex).tag != name()) return null
                    space()
                    if (text.getOrNull(i++) != '>') return null
                    continue
                }
                val tag = name()
                if (tag.isEmpty() || tag.length > 240 || i >= caret || stack.size >= 64) return null
                val prefixes = stack.lastOrNull()?.prefixes.orEmpty().toMutableSet()
                val fields = mutableSetOf<String>()
                var start = -1
                var end = -1
                var assigned = false
                var count = 0
                while (true) {
                    val before = i
                    space()
                    val at = i
                    val key = name()
                    val stop = i
                    val current = caret in at..stop && before < at
                    if (current) {
                        start = at
                        end = stop
                    }
                    if (key.isEmpty()) break
                    if (at == before || key.length > 128 || ++count > 128) return null
                    space()
                    if (text.getOrNull(i) != '=') {
                        if (!current) return null
                        i = stop
                        continue
                    }
                    if (current) assigned = true
                    i++
                    space()
                    val quote = text.getOrNull(i++) ?: return null
                    if (quote != '"' && quote != '\'') return null
                    val closing = text.indexOf(quote, i)
                    if (closing < 0 || caret in i..closing) return null
                    if (key.startsWith("xmlns:")) {
                        val prefix = key.substringAfter(':')
                        if (current || prefix.isEmpty()) return null
                        if (text.substring(i, closing) == AUTO) prefixes.add(prefix) else prefixes.remove(prefix)
                    } else if (!current) fields.add(key)
                    i = closing + 1
                }
                if (start >= 0) {
                    val typed = text.substring(start, end)
                    val prefix = if (':' in typed) typed.substringBefore(':').takeIf { it in prefixes }
                                 else prefixes.singleOrNull()
                    val present = fields.filter { it.substringBefore(':', "") in prefixes }
                        .mapTo(mutableSetOf()) { it.substringAfter(':') }
                    return Site(tag, prefix ?: return null, present, start, end, assigned)
                }
                if (text.startsWith("/>", i)) i += 2
                else if (text.getOrNull(i++) == '>') stack.add(Frame(tag, prefixes))
                else return null
            }
            return null
        }
    }
}
