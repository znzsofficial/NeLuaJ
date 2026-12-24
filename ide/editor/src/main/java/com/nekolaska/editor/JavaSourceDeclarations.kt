package com.nekolaska.editor

import com.nekolaska.language.RunSnapshot

/** Java 8 source hints only. Never load classes or evaluate field initializers.
 * Sora's general code highlighter does not expose a Java token stream. */
internal object JavaSourceDeclarations {
    data class Member(val name: String, val type: String, val params: List<String>?, val static: Boolean,
                      val varargs: Boolean = false, val element: String? = null)

    private val modifiers = setOf("public", "protected", "private", "static", "final", "abstract",
        "synchronized", "native", "volatile", "transient", "strictfp", "default")

    // Share immutable signatures only. Navigation still needs offsets from the exact source.
    private class Signatures(val bytes: Int, val rows: List<Member>)
    private const val CACHE_ENTRIES = 64
    private const val CACHE_SOURCE_BYTES = 512 * 1024
    private val signatures = LinkedHashMap<Pair<String, String>, Signatures>(16, .75f, true)

    fun signatures(source: String, name: String): List<Member> {
        val bytes = source.encodeToByteArray(throwOnInvalidSequence = true)
        val key = name to LuaDefinitions.draftVersion(bytes)
        synchronized(signatures) { signatures[key]?.let { return it.rows } }
        val rows = read(source, name)
        if (rows.size <= EditorCompletion.MAX_CHOICES && !Thread.currentThread().isInterrupted) synchronized(signatures) {
            signatures[key] = Signatures(bytes.size, rows)
            while (signatures.size > CACHE_ENTRIES || signatures.values.sumOf { it.bytes } > CACHE_SOURCE_BYTES)
                signatures.remove(signatures.keys.first())
        }
        return rows
    }

    fun read(source: String, binaryName: String, location: ((Member, Int) -> Unit)? = null): List<Member> {
        // Unicode escapes are translated before Java comments are recognized.
        if (source.length > RunSnapshot.JAVA_FILE_BYTES || "\\u" in source) return emptyList()
        val simple = binaryName.substringAfterLast('.')
        val offsets = if (location == null) null else mutableListOf<Int>()
        val tokens = scan(source, offsets) ?: return emptyList()
        val header = Cursor(tokens)
        if (!header.take("package") || header.qualified() != binaryName.substringBeforeLast('.') ||
            !header.take(";")) return emptyList()
        while (header.take("import")) {
            header.take("static")
            header.qualified() ?: return emptyList()
            if (header.take(".") && !header.take("*")) return emptyList()
            if (!header.take(";")) return emptyList()
        }
        val flags = header.flags() ?: return emptyList()
        if ("public" !in flags) return emptyList()
        val face = header.take("interface")
        if (!face && !header.take("class")) return emptyList()
        val classToken = header.at
        if (header.id() != simple) return emptyList()
        while (!header.take("{")) if (header.next() == null) return emptyList()
        val result = mutableListOf<Member>()
        var defaultCtor = !face && "abstract" !in flags
        var start = header.at
        var depth = 1
        var initializer = false
        for (i in start until tokens.size) {
            val token = tokens[i]
            if (token == "}") {
                if (--depth == 0) {
                    if (defaultCtor && start == i) {
                        val ctor = Member("<init>", binaryName, emptyList(), false)
                        result.add(ctor)
                        location?.invoke(ctor, offsets!![classToken])
                    }
                    return result
                }
                if (depth == 1 && !initializer) start = i + 1
                continue
            }
            if (depth == 1 && token == "=") initializer = true
            if (depth == 1 && (token == ";" || token == "{" && !initializer)) {
                if (i - start > 512 || result.size >= 512) return emptyList()
                val part = Cursor(tokens.subList(start, i))
                val memberFlags = part.flags()
                if (memberFlags == null || part.constructor(simple)) defaultCtor = false
                if (memberFlags != null && (face || "public" in memberFlags) &&
                    "private" !in memberFlags && "protected" !in memberFlags) {
                    part.member(binaryName, "static" in memberFlags, face)?.let { member ->
                        result.add(member)
                        location?.invoke(member, offsets!![start + part.nameToken])
                    }
                }
                initializer = false
                start = i + 1
            }
            if (token == "{") depth++
        }
        return result
    }

    private class Cursor(private val tokens: List<String>) {
        var at = 0
        var nameToken = -1
        fun next() = tokens.getOrNull(at++)
        fun take(value: String): Boolean {
            if (tokens.getOrNull(at) != value) return false
            at++
            return true
        }
        fun id(): String? = tokens.getOrNull(at)?.takeIf { Character.isJavaIdentifierStart(it[0]) }
            ?.also { at++ }
        fun qualified(): String? {
            val name = StringBuilder(id() ?: return null)
            while (take(".")) {
                val part = id()
                if (part == null) { at--; break }
                name.append('.').append(part)
            }
            return name.toString()
        }
        private fun balanced(open: String, close: String): Boolean {
            if (!take(open)) return true
            var depth = 1
            while (depth > 0) when (next() ?: return false) {
                open -> depth++
                close -> depth--
            }
            return true
        }
        fun flags(): Set<String>? {
            val found = mutableSetOf<String>()
            while (true) when {
                take("@") -> {
                    qualified() ?: return null
                    if (!balanced("(", ")")) return null
                }
                tokens.getOrNull(at) in modifiers -> found.add(tokens[at++])
                else -> return if (balanced("<", ">")) found else null
            }
        }
        fun constructor(simple: String) = tokens.getOrNull(at) == simple && tokens.getOrNull(at + 1) == "("
        private var element: String? = null
        private fun type(): String? {
            val name = qualified() ?: return null
            val start = at
            if (!balanced("<", ">")) return null
            if (at > start) {
                val args = Cursor(tokens.subList(start + 1, at - 1))
                val first = args.qualified()
                val value = when (name) {
                    "java.util.List", "java.util.ArrayList", "java.util.LinkedList" -> first
                    "java.util.Map", "java.util.HashMap", "java.util.LinkedHashMap" ->
                        if (first != null && args.take(",")) args.qualified() else null
                    else -> null
                }
                element = value?.takeIf { '.' in it && args.at == args.tokens.size }
            }
            val suffix = StringBuilder()
            while (take("[")) {
                if (!take("]")) return null
                suffix.append("[]")
            }
            return name + suffix
        }
        fun member(binary: String, static: Boolean, face: Boolean): Member? {
            if (tokens.getOrNull(at) in setOf("class", "interface", "enum")) return null
            val ctor = constructor(binary.substringAfterLast('.'))
            val type = if (ctor) binary else type() ?: return null
            val resultElement = element?.takeUnless { type.endsWith("[]") }
            nameToken = at
            val name = id() ?: return null
            if (!take("(")) {
                if (at != tokens.size && !take("=")) return null
                return Member(name, type, null, static || face, element = resultElement)
            }
            val params = mutableListOf<String>()
            var varargs = false
            if (!take(")")) {
                do {
                    if (varargs) return null
                    flags() ?: return null
                    val parameter = type() ?: return null
                    varargs = take("...")
                    params.add(if (varargs) "$parameter[]" else parameter)
                    id() ?: return null
                } while (take(","))
                if (!take(")")) return null
            }
            if (at != tokens.size && !take("throws")) return null
            return Member(if (ctor) "<init>" else name, type, params, static, varargs, resultElement)
        }
    }

    private fun scan(text: String, offsets: MutableList<Int>?): List<String>? {
        var i = 0
        val tokens = mutableListOf<String>()
        while (i < text.length) {
            if (tokens.size >= 32768) return null
            val start = i
            val c = text[i++]
            when {
                c.isWhitespace() -> continue
                c == '/' && text.getOrNull(i) == '/' -> {
                    while (i < text.length && text[i] != '\n' && text[i] != '\r') i++
                    continue
                }
                c == '/' && text.getOrNull(i) == '*' -> {
                    val end = text.indexOf("*/", i + 1)
                    if (end < 0) break
                    i = end + 2
                    continue
                }
                c == '"' || c == '\'' -> {
                    while (i < text.length) {
                        val ch = text[i++]
                        if (ch == c) break
                        if (ch == '\r' || ch == '\n') return null
                        if (ch == '\\' && i < text.length) i++
                    }
                    offsets?.add(start)
                    tokens.add("#")
                    continue
                }
                c == '.' && text.startsWith("..", i) -> i += 2
                Character.isJavaIdentifierStart(c) ->
                    while (i < text.length && Character.isJavaIdentifierPart(text[i])) i++
            }
            offsets?.add(start)
            tokens.add(text.substring(start, i))
        }
        return tokens
    }
}
