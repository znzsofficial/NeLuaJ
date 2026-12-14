package com.nekolaska.editor

import com.androlua.layout.LayoutSource
import org.luaj.LuaTable
import org.luaj.LuaValue

/** Per-editor vocabulary. Project symbols are never added to these indexes. */
class LuaVocabulary {
    private val names = Index()
    private val classes = Index()
    private val simpleClasses = Index()
    private val paths = mutableMapOf<String, MutableList<String>>()
    private val packages = mutableMapOf<String, Index>()
    @Volatile private var ready = false

    @Synchronized fun addNames(values: Array<String>): LuaVocabulary = apply {
        if (!ready) names.add(values, MAX_NAMES, false)
    }

    /** The host already supplies top-level paths. Never load a class or scan a project here. */
    @Synchronized fun addClasses(values: List<String>): LuaVocabulary = apply {
        if (!ready) for (path in values.asSequence().take(MAX_NAMES)) {
            if (path.length <= LuaClassPath.LIMIT && path.contains('.') &&
                path.split('.').all(identifier::matches)) classes.add(path)
        }
    }

    @Synchronized fun addPackage(name: String, values: Array<String>): LuaVocabulary = apply {
        if (!ready && identifier.matches(name) && (name in packages || packages.size < MAX_PACKAGES)) {
            packages.getOrPut(name) { Index() }.add(values, MAX_MEMBERS, true)
        }
    }

    @Synchronized fun publish() {
        if (ready) return
        for (path in classes.freeze()) {
            val name = path.substringAfterLast('.')
            simpleClasses.add(name)
            paths.getOrPut(name) { mutableListOf() }.add(path)
        }
        simpleClasses.freeze()
        names.freeze()
        packages.values.forEach { it.freeze() }
        ready = true
    }

    fun isReady() = ready

    fun completeClass(text: String, caret: Int): LuaValue {
        if (!ready || paths.isEmpty() || text.length > 128 * 1024 || caret !in 2..text.length) return LuaValue.NIL
        return try {
            val query = LuaClassPath.locate(text, caret) ?: return LuaValue.NIL
            val matches = if ('.' in query.prefix) classes.matches(query.prefix) else {
                simpleClasses.matches(query.prefix, includeExact = true).asSequence()
                    .flatMap { paths.getValue(it) }.take(MAX_CHOICES).toList()
            }
            if (matches.isEmpty() || !query.valid(text, ::safeReceiver)) return LuaValue.NIL
            LuaTable().apply {
                set("java", LuaValue.TRUE)
                set("start", query.start)
                set("finish", query.end)
                matches.forEachIndexed { i, path ->
                    set(i + 1, LuaTable().apply {
                        set("kind", "class")
                        set("label", path)
                        set("insert", path)
                        set("caret", path.length + caret - query.end)
                    })
                }
            }
        } catch (_: RuntimeException) {
            LuaValue.NIL
        } catch (_: StackOverflowError) {
            LuaValue.NIL
        }
    }

    fun complete(text: String, caret: Int): LuaValue {
        if (!ready || text.length > LuaDefinitions.LIMIT || caret !in 2..text.length) return LuaValue.NIL
        var start = caret
        while (start > 0 && (text[start - 1].isLetterOrDigit() || text[start - 1] == '_')) {
            if (caret - start == MAX_PREFIX) return LuaValue.NIL
            start--
        }
        val prefix = text.substring(start, caret)
        val qualified = start > 0 && text[start - 1] in ".:"
        if (!qualified && prefix.length < 2) return LuaValue.NIL
        return try {
            // A placeholder makes an empty member a normal token. Matching both ends
            // excludes comments, strings, numeric fragments and edits inside a word.
            val sample = if (prefix.isEmpty()) text.replaceRange(caret, caret, "_") else text
            val end = if (prefix.isEmpty()) caret + 1 else caret
            val tokens = LayoutSource.sourceTokens(sample)
            val i = tokens.indexOfFirst { it.start == start && it.end == end && it.kind == "name" }
            if (i < 0) return LuaValue.NIL
            val index = if (qualified) {
                val owner = tokens.getOrNull(i - 2) ?: return LuaValue.NIL
                val members = packages[owner.text] ?: return LuaValue.NIL
                if (owner.end != start - 1 || !safeReceiver(tokens, i - 2)) return LuaValue.NIL
                members
            } else {
                if (tokens.getOrNull(i - 1)?.text in separators) return LuaValue.NIL
                names
            }
            val matches = index.matches(prefix, tokens.getOrNull(i + 1)?.text == "(")
            if (matches.isEmpty()) return LuaValue.NIL
            LuaTable().apply {
                set("start", start)
                set("vocabulary", LuaValue.TRUE)
                matches.forEachIndexed { n, name -> set(n + 1, LuaValue.valueOf(name)) }
            }
        } catch (_: RuntimeException) {
            // Incomplete and unsupported syntax must not fall back to a global name.
            LuaValue.NIL
        } catch (_: StackOverflowError) {
            LuaValue.NIL
        }
    }

    private fun safeReceiver(tokens: List<LayoutSource.Token>, receiver: Int): Boolean {
        val scopes = LuaScopes(tokens)
        val owner = tokens[receiver].text
        if (scopes.field(receiver) || !scopes.field(receiver + 2) || scopes.declaration(receiver) >= 0) return false
        // A rebinding, alias or dynamic access can change any entry in the package,
        // including after the caret if a closure is involved. Accept direct reads only.
        for (i in tokens.indices) {
            val token = tokens[i]
            if (token.kind != "name" || scopes.field(i)) continue
            if (token.text == "_ENV" || token.text == "_G") return false
            if (token.text != owner) continue
            if (tokens.getOrNull(i - 1)?.text == "function" || !scopes.field(i + 2) ||
                tokens.getOrNull(i + 2)?.kind != "name" || scopes.assignmentAt(i + 3) ||
                scopes.possibleAssignmentComma(i + 3)) return false
        }
        return true
    }

    // Prefer the typed case, so e.g. "pr" still offers print ahead of Android
    // classes starting with Pr. Binary search bounds both passes on a large list.
    private class Index {
        private var building: MutableSet<String>? = mutableSetOf()
        private lateinit var exact: List<String>
        private lateinit var folded: List<String>

        fun add(path: String) {
            building?.let { if (it.size < MAX_NAMES) it.add(path) }
        }

        fun add(values: Array<String>, limit: Int, methods: Boolean) {
            val entries = building ?: return
            for (i in 0 until minOf(values.size, limit)) {
                if (entries.size >= limit) break
                val name = values[i]
                if (identifier.matches(if (methods) name.removeSuffix("()") else name)) entries.add(name)
            }
        }

        fun freeze(): List<String> {
            exact = checkNotNull(building).sorted()
            folded = exact.sortedWith(String.CASE_INSENSITIVE_ORDER)
            building = null
            return exact
        }

        fun matches(prefix: String, call: Boolean = false, includeExact: Boolean = false): Set<String> {
            val choices = linkedSetOf<String>()
            for (ignoreCase in listOf(false, true)) {
                val entries = if (ignoreCase) folded else exact
                var low = 0
                var high = entries.size
                while (low < high) {
                    val mid = (low + high) ushr 1
                    if (entries[mid].compareTo(prefix, ignoreCase) < 0) low = mid + 1 else high = mid
                }
                for (i in low until entries.size) {
                    val name = entries[i]
                    if (!name.startsWith(prefix, ignoreCase)) break
                    val insertion = if (call) name.removeSuffix("()") else name
                    if (includeExact || insertion != prefix) choices.add(insertion)
                    if (choices.size == MAX_CHOICES) return choices
                }
            }
            return choices
        }
    }

    private companion object {
        const val MAX_NAMES = 65_536
        const val MAX_PACKAGES = 64
        const val MAX_MEMBERS = 2_048
        const val MAX_PREFIX = 80
        const val MAX_CHOICES = 12
        val identifier = Regex("[A-Za-z_][A-Za-z0-9_]{0,127}")
        val separators = setOf(".", ":", "::", "..", "...")
    }
}
