package com.nekolaska.editor

import com.nekolaska.layout.LayoutSource

/** Per-editor vocabulary. Project symbols are never added to these indexes. */
internal class EditorVocabulary {
    data class Choices(val start: Int, val end: Int, val names: List<String>, val owner: String? = null)
    private val names = Index()
    private val classes = Index()
    private val simpleClasses = Index()
    private val paths = mutableMapOf<String, MutableList<String>>()
    private val packages = mutableMapOf<String, Index>()
    @Volatile private var ready = false

    @Synchronized fun addNames(values: Array<String>): EditorVocabulary = apply {
        if (!ready) names.add(values, MAX_NAMES, false)
    }

    /** The host already supplies top-level paths. Never load a class or scan a project here. */
    @Synchronized fun addClasses(values: List<String>): EditorVocabulary = apply {
        if (!ready) for (path in values.asSequence().take(MAX_NAMES)) {
            if (path.length <= LuaClassPath.LIMIT && path.contains('.') &&
                path.split('.').all(identifier::matches)) classes.add(path)
        }
    }

    @Synchronized fun addPackage(name: String, values: Array<String>): EditorVocabulary = apply {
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

    /** Reuse the published completion index; browsing must never add project classes. */
    internal fun browseClasses(prefix: String): List<String> {
        if (!ready || prefix.isEmpty()) return emptyList()
        val needle = prefix.replace('$', '.')
        return classes.all().filter { name ->
            name.replace('$', '.').contains(needle, ignoreCase = true)
        }
    }

    private fun classMatches(prefix: String, exact: Boolean = false): List<String> =
        if ('.' in prefix) classes.matches(prefix, includeExact = exact).toList()
        else simpleClasses.matches(prefix, includeExact = true).asSequence()
            .flatMap { paths.getValue(it) }.take(MAX_CHOICES).toList()

    /** Bare class prefixes need quotes. Accept only module headers, never an
     * ordinary dotted expression, a comment or the middle of an existing path. */
    fun completeBareImport(text: String, caret: Int, project: (String) -> List<String> = { emptyList() }): Choices? {
        if (!ready || paths.isEmpty() || text.length > LuaBufferTokens.MAX_UNITS || caret !in 2..text.length) return null
        val match = bareImport.find(text.substring(maxOf(0, caret - LuaClassPath.LIMIT - 24), caret)) ?: return null
        val prefix = match.groupValues[1]
        val start = caret - prefix.length
        val tail = text.getOrNull(caret)
        if (tail != null && !tail.isWhitespace() && tail != ';') return null
        val matches = (project(prefix) + classMatches(prefix, exact = true)).distinct().take(MAX_CHOICES)
        if (matches.isEmpty()) return null
        return try {
            val tokens = LuaBufferTokens.read(text)
            val name = tokens.indexOfFirst { it.start == start && it.kind == "name" }
            if (name < 1 || tokens[name - 1].text != "import") return null
            var i = 0
            while (i < name - 1) {
                if (tokens[i].text == ";") { i++; continue }
                if (tokens[i].text != "import") return null
                val path = i + if (tokens[i + 1].text == "type") 2 else 1
                if (tokens.getOrNull(path)?.kind != "string") return null
                i = path + 1
                if (tokens.getOrNull(i)?.text == "as") {
                    if (tokens.getOrNull(i + 1)?.kind != "name") return null
                    i += 2
                }
            }
            if (i != name - 1) return null
            val next = tokens.firstOrNull { it.start >= caret }
            if (next != null && next.line == tokens[name].line && next.text !in setOf(";", "as")) return null
            Choices(start, caret, matches)
        } catch (_: IllegalStateException) { null }
    }

    fun completeClass(text: String, caret: Int, project: (String) -> List<String> = { emptyList() }): Choices? {
        if (!ready || paths.isEmpty() || text.length > 128 * 1024 || caret !in 2..text.length) return null
        return try {
            val query = LuaClassPath.locate(text, caret) ?: return null
            val matches = (project(query.prefix) + classMatches(query.prefix)).distinct().take(MAX_CHOICES)
            if (matches.isEmpty() || !query.valid(text, ::safeReceiver)) return null
            Choices(query.start, query.end, matches)
        } catch (_: RuntimeException) {
            null
        } catch (_: StackOverflowError) {
            null
        }
    }

    fun complete(text: String, caret: Int): Choices? {
        if (!ready || text.length > LuaDefinitions.LIMIT || caret !in 2..text.length) return null
        var start = caret
        while (start > 0 && (text[start - 1].isLetterOrDigit() || text[start - 1] == '_')) {
            if (caret - start == MAX_PREFIX) return null
            start--
        }
        val prefix = text.substring(start, caret)
        val qualified = start > 0 && text[start - 1] in ".:"
        if (!qualified && prefix.length < 2) return null
        return try {
            // A placeholder makes an empty member a normal token. Matching both ends
            // excludes comments, strings, numeric fragments and edits inside a word.
            val sample = if (prefix.isEmpty()) text.replaceRange(caret, caret, "_") else text
            val end = if (prefix.isEmpty()) caret + 1 else caret
            val tokens = LayoutSource.sourceTokens(sample)
            val i = tokens.indexOfFirst { it.start == start && it.end == end && it.kind == "name" }
            if (i < 0) return null
            val index = if (qualified) {
                val owner = tokens.getOrNull(i - 2) ?: return null
                val members = packages[owner.text] ?: return null
                if (owner.end != start - 1 || !safeReceiver(tokens, i - 2)) return null
                members
            } else {
                if (tokens.getOrNull(i - 1)?.text in separators) return null
                names
            }
            val matches = index.matches(prefix, tokens.getOrNull(i + 1)?.text == "(",
                limit = if (qualified) MAX_MEMBERS else MAX_CHOICES)
            if (matches.isEmpty()) return null
            Choices(start, caret, matches.toList(), if (qualified) tokens[i - 2].text else null)
        } catch (_: RuntimeException) {
            // Incomplete and unsupported syntax must not fall back to a global name.
            null
        } catch (_: StackOverflowError) {
            null
        }
    }

    private fun safeReceiver(tokens: List<LayoutSource.Token>, receiver: Int) =
        safeReceiver(tokens, receiver, LuaScopes(tokens))

    internal fun safeReceiver(tokens: List<LayoutSource.Token>, receiver: Int, scopes: LuaScopes): Boolean {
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

        fun all(): List<String> = exact

        fun freeze(): List<String> {
            exact = checkNotNull(building).sorted()
            folded = exact.sortedWith(String.CASE_INSENSITIVE_ORDER)
            building = null
            return exact
        }

        fun matches(prefix: String, call: Boolean = false, includeExact: Boolean = false,
                    limit: Int = MAX_CHOICES): Set<String> {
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
                    if (choices.size == limit) return choices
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
        const val MAX_CHOICES = 256
        val bareImport = Regex("""\bimport[ \t]+([A-Za-z_][A-Za-z0-9_.]{1,255})\z""")
        val identifier = Regex("[A-Za-z_][A-Za-z0-9_$]{0,127}")
        val separators = setOf(".", ":", "::", "..", "...")
    }
}
