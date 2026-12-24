package com.nekolaska.editor

import com.nekolaska.layout.LayoutSource
import com.nekolaska.language.TaskApi
import java.io.File

/** Literal arguments only. A row never carries a URL, permission grant or file handle. */
internal object ProjectArgumentHints {
    class Choices(val rows: List<NativeCompletion.Row>, val validate: (Map<File, String>) -> Boolean)
    private val widgetPrefix = Regex("""["']([a-zA-Z0-9_.]{0,128})\z""")

    private fun widget(text: String, caret: Int, context: Lazy<ProjectJavaHints>,
                       vocabulary: EditorVocabulary): Choices? {
        if ("nativeView" !in text) return null
        val prefix = widgetPrefix.find(text.substring(maxOf(0, caret - 129), caret))?.groupValues?.get(1)
            ?: return null
        val start = caret - prefix.length
        val quote = text[start - 1]
        val sample = if (caret == text.length) text + quote else text
        if (sample[caret] != quote) return null
        val tokens = LuaBufferTokens.read(sample)
        val arg = tokens.indexOfFirst { it.start == start - 1 && it.end == caret + 1 && it.literal == prefix }
        val owner = arg - 8
        if (owner < 0 || tokens[owner].text != "ui" || tokens[owner + 1].text != "." ||
            tokens[owner + 2].text != "nativeView" || tokens[owner + 3].text != "(" ||
            tokens[arg - 3].text != "," || tokens[arg - 1].text != "," ||
            (arg < tokens.lastIndex && tokens[arg + 1].text != ")")) return null
        val syntax = LuaCompletionSyntax.parse(tokens, arg == tokens.lastIndex, sample.length)
        if (!vocabulary.safeReceiver(syntax.tokens, owner, syntax.scopes)) return null
        val project = context.value
        val names = project.profile.widgets()
        val rows = names.filter { it != prefix && (it.startsWith(prefix) ||
            it.substringAfterLast('.').startsWith(prefix, true)) }.map { name ->
            NativeCompletion.Row(name, "class", project.detail, replacement =
                NativeCompletion.Replacement(start, caret, name, start + name.length))
        }
        return if (rows.isEmpty()) null else Choices(rows, project.validate ?: return null)
    }
    private val call = Regex("""\b(page|http|permission)\s*\.\s*(open|get|cancel|request)\s*\(\s*(["'])([^"'\\\r\n]{0,128})\z""")

    private val endpoint = Regex("""\bendpoint\s*=\s*(["'])([^"'\\\r\n]{0,128})\z""")

    private fun option(document: SourceSnapshot, caret: Int, match: MatchResult,
                       context: Lazy<ProjectJavaHints>): Choices? {
        val (quote, prefix) = match.destructured
        val sample = document.sample(caret, caret, if (caret == document.source.length) quote + "})" else "")
        if (sample.text[caret] != quote.single()) return null
        val ast = sample.analysis.parsed ?: return null
        val target = caret - prefix.length - 1
        val receiver = HttpRequestOptions.endpoints(ast).entries.singleOrNull { (_, value) ->
            val token = ast.tokens[value]
            token.start == target && token.end == caret + 1 && token.literal == prefix
        }?.key ?: return null
        if (!TaskApi.isReceiver(ast, ast.tokens[receiver].start, "http")) return null
        return choices(context.value, ProjectArgument.ENDPOINT, quote, prefix, caret)
    }

    fun query(document: SourceSnapshot, caret: Int, context: Lazy<ProjectJavaHints>,
              vocabulary: EditorVocabulary): Choices? {
        val text = document.source
        if (!EditorDialect.usesNeLua(text)) return null
        val tail = text.substring(maxOf(0, caret - 200), caret)
        endpoint.find(tail)?.let { return option(document, caret, it, context) }
        val match = call.find(tail)
            ?: return widget(text, caret, context, vocabulary)
        val (owner, method, quote, prefix) = match.destructured
        val argument = ProjectArgument.forCall(owner, method) ?: return null
        val start = caret - prefix.length
        val sample = if (caret == text.length) text + quote else text
        if (sample[caret] != quote.single()) return null
        val tokens = LayoutSource.sourceTokens(sample)
        val arg = tokens.indexOfFirst { it.start == start - 1 && it.end == caret + 1 && it.literal == prefix }
        if (arg < 4 || tokens[arg - 4].start != caret - match.value.length ||
            tokens[arg - 4].text != owner || tokens[arg - 3].text != "." ||
            tokens[arg - 2].text != method || tokens[arg - 1].text != "(") return null
        val next = tokens.getOrNull(arg + 1)?.text
        if (next != null && next != ")" && !(argument == ProjectArgument.PAGE && next == ",")) return null
        val syntax = LuaCompletionSyntax.parse(tokens, arg == tokens.lastIndex, sample.length)
        if (!vocabulary.safeReceiver(syntax.tokens, arg - 4, syntax.scopes)) return null
        return choices(context.value, argument, quote, prefix, caret)
    }

    private fun choices(project: ProjectJavaHints, argument: ProjectArgument, quote: String,
                        prefix: String, caret: Int): Choices? {
        val start = caret - prefix.length
        val config = project.config ?: return null
        val keys = argument.keys(config)
        val rows = keys.filter { it.startsWith(prefix) && it != prefix }.map { key ->
            val escaped = key.replace("\\", "\\\\").replace(quote, "\\" + quote)
            NativeCompletion.Row(key, "resource", "nelua.json 的 ${argument.section}",
                replacement = NativeCompletion.Replacement(start, caret, escaped, start + escaped.length))
        }
        if (rows.isEmpty()) return null
        return Choices(rows, project.validate ?: return null)
    }
}
