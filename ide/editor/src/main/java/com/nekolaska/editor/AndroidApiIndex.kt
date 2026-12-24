package com.nekolaska.editor

import com.nekolaska.layout.RuntimeProfile
import java.io.File

/** The IDE may contain more classes than the selected application runtime. */
internal class AndroidApiIndex private constructor(private val vocabulary: EditorVocabulary,
                                                   private val catalog: JavaCatalog, private val project: Project?) {
    constructor(vocabulary: EditorVocabulary, catalog: JavaCatalog) : this(vocabulary, catalog, null)

    /** Resolve against the editor revision and its drafts, never a completion repair. */
    fun definition(root: File, document: SourceSnapshot, caret: Int, drafts: Map<File, String>): JavaDefinition? =
        JavaDefinition.resolve(catalog, root, document, caret, drafts)?.takeIf { it.validate(drafts) }

    /** Browser only. Project declarations must never enter the shared platform dictionary. */
    private class Project(val root: String, val path: String, val drafts: Map<File, String>) {
        // Freeze the configuration when opening the browser, before the first signature query.
        val hints = lazyOf(ProjectJavaHints.read(root, path, drafts[File(path)].orEmpty(), drafts))
        val imports = ProjectJavaHints.imports(root, path)
        val entries = imports.names.associateWith { name ->
            Entry(name, RuntimeProfile.LITE, if (name in imports.sources) "工程源码" else "本地依赖")
        }
        fun exact(name: String) = entries[name] ?: if (imports.nestedLibraryType(name))
            Entry(name, RuntimeProfile.LITE, "本地依赖") else null
        class Lookup(val name: String, val members: ProjectJavaMembers, val catalog: JavaCatalog)
        @Volatile var last: Lookup? = null
    }

    fun forProject(root: File, path: File, drafts: Map<File, String>): AndroidApiIndex {
        val anchor = if (path.extension == "lua") path else root.resolve("main.lua")
        return AndroidApiIndex(vocabulary, catalog, Project(root.path, anchor.path, drafts))
    }

    /** Worker only. Recheck the viewed archive and any Java draft before publishing an import. */
    fun validate(entry: Entry, drafts: Map<File, String> = project?.drafts.orEmpty()): Boolean {
        val scope = project ?: return entry.origin == null
        if (scope.hints.value.validate?.invoke(drafts) != true) return false
        if (entry.origin == null) return entry.available(scope.hints.value.profile)
        val viewed = scope.last ?: return false
        return viewed.name == entry.name && viewed.members.used && scope.imports.validate() &&
            viewed.members.validate(drafts)
    }
    companion object {
        private val classPath = Regex("""[A-Za-z_$][A-Za-z0-9_$]*(?:\.[A-Za-z_$][A-Za-z0-9_$]*)*""")

        /** Only inspect the selection or the adjacent identifier, never parse the document on a caret move. */
        fun term(text: CharSequence, start: Int, end: Int): String {
            if (start !in 0..text.length || end !in start..text.length || end - start > 256) return ""
            var left = start
            var right = end
            if (start == end) {
                fun part(c: Char) = c == '_' || c == '$' || c.isLetterOrDigit()
                while (left > 0 && right - left <= 256 && part(text[left - 1])) left--
                while (right < text.length && right - left <= 256 && part(text[right])) right++
            }
            if (right - left !in 1..256) return ""
            return text.subSequence(left, right).toString().trim().takeIf(classPath::matches).orEmpty()
        }
    }

    data class Entry(val name: String, val minimum: RuntimeProfile, val origin: String? = null) {
        fun available(profile: RuntimeProfile?) = origin != null || profile == null || profile.allowsClass(name)
        fun label(profile: RuntimeProfile?): String = when {
            origin != null -> "$name（$origin）"
            profile == null -> "$name（${minimum.id}）"
            profile.allowsClass(name) -> name
            else -> "$name 需要 ${minimum.id}"
        }
    }

    fun classes(query: String, profile: RuntimeProfile?): List<Entry> {
        val prefix = query.trim()
        if (prefix.length > 256) return emptyList()
        val local = project?.entries?.values.orEmpty().filter {
            it.name.replace('$', '.').contains(prefix.replace('$', '.'), true)
        }
        if (prefix.isEmpty()) return local.sortedBy { it.name }
        val platform = vocabulary.browseClasses(prefix).mapNotNull { name ->
            RuntimeProfile.values().firstOrNull { it.allowsClass(name) }?.let { Entry(name, it) }
        }
        fun rank(entry: Entry): Int {
            val name = entry.name
            val simple = name.substringAfterLast('.').substringAfterLast('$')
            return when {
                name.replace('$', '.').equals(prefix.replace('$', '.'), true) -> 0
                simple.equals(prefix, true) -> 1
                simple.startsWith(prefix, true) -> 2
                name.startsWith(prefix, true) -> 3
                else -> 4
            }
        }
        return (local + platform).sortedWith(compareBy(::rank, { !it.available(profile) },
            { it.origin == null }, { it.name }))
    }

    fun definitionEntry(name: String, profile: RuntimeProfile?): Entry? = project?.exact(name)
        ?: unique(name, classes(name, profile))

    /** Do not guess between packages or turn a prefix into an exact match. */
    fun unique(query: String, matches: List<Entry>): Entry? = matches.singleOrNull {
        it.name.replace('$', '.') == query.replace('$', '.') || it.name.substringAfterLast('.') == query
    }

    /** No class initialization or evaluation of static field values. */
    fun signatures(entry: Entry, profile: RuntimeProfile?, filter: String): List<String> {
        val name = entry.name
        // The caller's profile can be newer than the browser's frozen project snapshot.
        if (!entry.available(profile) || !entry.available(project?.hints?.value?.profile)) return emptyList()
        val visible = if (entry.origin == null) {
            if (!(profile ?: entry.minimum).allowsClass(name)) return emptyList()
            catalog
        } else {
            val scope = project ?: return emptyList()
            if (scope.exact(name) != entry) return emptyList()
            scope.last?.takeIf { it.name == name }?.catalog ?: run {
                val members = ProjectJavaMembers(scope.root, scope.path, scope.drafts, scope.hints)
                val local = catalog.restricted(members) { scope.hints.value.profile.allowsClass(it) }
                local.constructors(name) // Finish the single-class snapshot before publishing it.
                scope.last = Project.Lookup(name, members, local)
                local
            }
        }
        val query = filter.trim()
        return buildList {
            fun addMembers(kind: String, items: List<JavaCatalog.Member>) {
                for (row in EditorCompletion.signatureRows(items)) {
                    val signature = "$kind  ${row.label}" + if (kind == "构造") "" else " : ${row.detail}"
                    if (signature.contains(query, ignoreCase = true)) add(signature)
                }
            }
            addMembers("构造", visible.constructors(name))
            addMembers("实例", visible.members(name, false))
            addMembers("静态", visible.members(name, true))
        }
    }
}
