package com.nekolaska.editor

import com.nekolaska.language.ModernLua
import com.nekolaska.language.ApplicationNames
import com.nekolaska.layout.RuntimeProfile
import java.io.File
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean

/** One immutable dictionary per host. Construct it and run queries on a worker.
 * The UI only needs the result's rows and a checked, single-operation edit. */
class NativeCompletion(classes: List<String> = emptyList()) {
    private val standard = NativeCompletionCatalog.words(false)
    private val modern = NativeCompletionCatalog.words(true)
    private val reflection = JavaCatalog()
    internal val api by lazy { AndroidApiIndex(imports, reflection) }
    private val imports = EditorVocabulary().apply {
        addClasses(classes.filter(NativeCompletionCatalog::platformClass))
        addClasses(RuntimeProfile.values().flatMap { it.classes() })
        publish()
    }

    companion object {
        fun classNames(index: String): List<String> = NativeCompletionCatalog.classNames(index)
    }

    /** Half-open replacement in the old buffer. The caret is absolute in the edited buffer. */
    data class Replacement(val start: Int, val end: Int, val text: String, val caret: Int)

    class Row internal constructor(
        val label: String, val kind: String, val detail: String,
        val index: Int? = null, val active: String? = null,
        val valueType: String? = null, val source: String? = null,
        val line: Int? = null, val role: String? = null,
        internal val replacement: Replacement? = null,
        val action: String? = if (replacement == null) null else "insert"
    ) {
        val selectable get() = replacement != null
    }

    class Result internal constructor(
        private val path: String, private val text: String, private val caret: Int,
        private val revision: Long, rows: List<Row>, private val check: ((Map<File, String>) -> Boolean)? = null,
        val tapReplacement: Boolean = false
    ) {
        val rows: List<Row> = Collections.unmodifiableList(rows)
        val needsValidation get() = check != null
        private val validated = AtomicBoolean()

        /** Worker only, immediately before accepting a project-dependent row. */
        @JvmOverloads fun validate(overlays: Map<File, String> = emptyMap()): Boolean {
            val verify = check ?: return true
            validated.set(false)
            val ok = try {
                !Thread.currentThread().isInterrupted && LuaDefinitions.consistent(File(path), text, overlays) && verify(overlays)
            } catch (_: Exception) { false }
            return ok.also { validated.set(it) }
        }

        /** revision must change on every edit and rebind, even if the user undoes it. */
        fun current(path: String, text: String, caret: Int, revision: Long = 0L): Boolean =
            revision == this.revision && caret == this.caret && path == this.path && text == this.text

        /** No IO here. A validation is good for one click, including failed stale clicks. */
        fun replacementPlan(row: Row, path: String, text: String, caret: Int, revision: Long = 0L): Replacement? {
            if (needsValidation && !validated.getAndSet(false)) return null
            if (!current(path, text, caret, revision) || row !in rows) return null
            return row.replacement
        }
    }

    @JvmOverloads fun query(root: String, path: String, text: String, caret: Int, inspect: Boolean = false,
                            revision: Long = 0L, overlays: Map<File, String> = emptyMap(),
                            explicit: Boolean = false, snapshot: SourceSnapshot? = null): Result? {
        if (path.endsWith(".xml")) return LayoutXmlHints.query(root, path, text, caret, inspect, revision, overlays)
        if (path.endsWith("nelua.json") && File(path) == File(root, "nelua.json"))
            return ConfigHints.query(path, text, caret, inspect, revision)
        if (!path.endsWith(".lua") || !LuaDefinitions.consistent(File(path), text, overlays) ||
            text.length > LuaBufferTokens.MAX_UNITS || caret !in 0..text.length ||
            Thread.currentThread().isInterrupted || text.getOrNull(caret)?.isLowSurrogate() == true) return null
        fun result(rows: List<Row>, check: ((Map<File, String>) -> Boolean)? = null) =
            Result(path, text, caret, revision, rows, check)
        return try {
            val java = lazy(LazyThreadSafetyMode.NONE) { ProjectJavaHints.read(root, path, text, overlays) }
            val vocabulary = if (EditorDialect.usesNeLua(text)) modern else standard
            // All three queries (class token, table key, bound View) share a lazy
            // library snapshot. Ordinary Lua completion still does no project IO.
            val project = if (vocabulary === modern && root.isNotEmpty())
                ProjectJavaMembers(root, path, overlays, java) else null
            val catalog = reflection.restricted(project) { java.value.profile.allowsClass(it) }
            fun checked(check: ((Map<File, String>) -> Boolean)?): ((Map<File, String>) -> Boolean)? {
                if (project?.used != true) return check
                val dependency = java.value
                return { drafts -> check?.invoke(drafts) != false &&
                    dependency.validate?.invoke(drafts) == true && project.validate(drafts) }
            }
            if (LayoutAssistance.layoutFile(path)) {
                val rows = LayoutAssistance.choices(text, caret, inspect, if (root.isEmpty()) null else catalog)
                if (rows.firstOrNull()?.kind == "class" && root.isNotEmpty()) {
                    val visible = rows.filter { catalog.allowsWidget(it.valueType ?: return@filter false) }
                    if (visible.isEmpty()) return null
                    return Result(path, text, caret, revision, visible, checked(java.value.validate), tapReplacement = inspect)
                }
                if (rows.isNotEmpty()) return Result(path, text, caret, revision, rows,
                    checked(if (java.isInitialized()) java.value.validate else null), tapReplacement = inspect)
            }
            val document = snapshot ?: SourceSnapshot(path, revision, text)
            if (document.path != path || document.source != text) return null
            val inspection = if (inspect && vocabulary === modern) document.analysis else null
            val syncUi = lazy(LazyThreadSafetyMode.NONE) { vocabulary === modern && java.value.syncUi }
            if (inspect) symbol(text, caret, inspection, catalog, syncUi)?.let { local ->
                if (project != null && local.valueType == null && LayoutViewHints.possible(text)) {
                    var end = caret
                    while (end < text.length && (text[end].isLetterOrDigit() || text[end] == '_')) end++
                    LayoutViewHints.query(File(root), File(path), text, end - local.label.length, end,
                        overlays, catalog, java, document.member(end, false), local)?.let { return result(it.rows, checked(it.validate)) }
                }
                return result(listOf(local), checked(if (java.isInitialized()) java.value.validate else null))
            }
            inspection?.parsed?.let { RuntimeReferences.syncHookAt(it, caret) }?.let { hook ->
                if (syncUi.value) return result(listOf(hookRow(hook)), java.value.validate)
            }
            if (caret < 2) return null
            var start = caret
            while (start > 0 && (text[start - 1].isLetterOrDigit() || text[start - 1] == '_')) start--
            val member = start > 0 && text[start - 1] in ".:"
            if (!inspect && !member && vocabulary === modern && caret - start >= 2 && text.startsWith("on", start) &&
                text.getOrNull(caret)?.let { it.isLetterOrDigit() || it == '_' } != true &&
                text.substring(0, start).trimEnd().endsWith("function") && syncUi.value) {
                val prefix = text.substring(start, caret)
                val before = text.substring(0, start)
                val suffix = text.substring(caret).trimStart()
                val rows = RuntimeReferences.hookCandidates(before, prefix).map { hook ->
                    val fill = suffix.startsWith("()") && hook.parameters.isNotEmpty()
                    val end = if (fill) text.length - suffix.length + 2 else caret
                    val insert = if (!fill && suffix.startsWith('(')) hook.name else hook.signature
                    hookRow(hook, Replacement(start, end, insert, start + insert.length))
                }
                if (rows.isNotEmpty()) return result(rows, java.value.validate)
            }
            val sample = document.member(caret, member && start == caret)
            val types = if (project != null && "import" in text && "type" in text)
                ImportedTypes(File(root), File(path), overlays) else null
            if (types != null) {
                val rows = types.pathRows(document, caret).ifEmpty { types.annotationRows(document, start, caret) }
                if (rows.isNotEmpty()) return result(rows, types.check(null))
            }
            val localImports by lazy(LazyThreadSafetyMode.NONE) {
                if (vocabulary === modern && root.isNotEmpty()) ProjectJavaHints.imports(root, path) else null
            }
            var resources: ProjectR? = null
            fun projectMatches(prefix: String): List<String> {
                val local = localImports ?: return emptyList()
                val names = local.names.filter {
                    (if ('.' in prefix) it else it.substringAfterLast('.')).startsWith(prefix, ignoreCase = true)
                }
                if (prefix != "R" && '.' !in prefix) return names
                val config = java.value.config ?: return names
                if (prefix != "R" && !(config.packageName + ".R").startsWith(prefix, true)) return names
                val symbols = local.resources(config, overlays) ?: return names
                resources = symbols
                return listOf(symbols.name) + names
            }
            fun classes(choices: EditorVocabulary.Choices, quote: Boolean): Result? {
                val project = java.value
                val local = localImports
                val names = choices.names.filter {
                    it == resources?.name || it in local?.names.orEmpty() || project.profile.allowsClass(it)
                }
                if (names.isEmpty()) return null
                return result(names.map { name ->
                    val insert = if (quote) "\"$name\"" else name
                    val after = choices.start + insert.length + caret - choices.end
                    val origin = when (name) {
                        resources?.name -> "工程资源　"
                        in local?.sources.orEmpty() -> "工程源码　"
                        in local?.names.orEmpty() -> "本地依赖　"
                        else -> ""
                    }
                    Row(name, "class", origin + project.detail,
                        replacement = Replacement(choices.start, choices.end, insert, after))
                }) { current -> project.validate?.invoke(current) != false &&
                    resources?.validate(current) != false &&
                    (names.none { it in local?.names.orEmpty() } || local?.validate() == true) }
            }
            if (vocabulary === modern) imports.completeBareImport(text, caret, ::projectMatches)?.let { return classes(it, true) }
            // An IME may move past the closing quote. Prefer valid class paths
            // over a generic bind(className) hint in that exact position.
            val afterQuote = text[caret - 1] == '\'' || text[caret - 1] == '"'
            if (afterQuote) imports.completeClass(text, caret, ::projectMatches)?.let { return classes(it, false) }
            if (vocabulary === modern && root.isNotEmpty() && LayoutViewHints.possible(text)) {
                LayoutViewHints.query(File(root), File(path), text, start, caret, overlays, catalog, java, sample)
                    ?.let { return result(it.rows, checked(it.validate)) }
            }
            // Most member reads are local or part of the host API. Avoid touching
            // the filesystem for them. Token-level checks stay in ProjectCompletion.
            val projectMember = member && ("require" in text || "res" in text)
            if (root.isNotEmpty() && (projectMember || LayoutAssistance.resourcePrefix(text, caret) != null)) {
                val project = ProjectCompletion.complete(root, path, text, caret, overlays)
                if (project != null) {
                    val kind = if (project.resourceKeys.isEmpty()) "module" else "resource"
                    return result(suggestions(project.items, caret, kind)) { project.valid(File(root), File(path), it) }
                }
            }
            if (root.isNotEmpty()) ProjectArgumentHints.query(document, caret, java, vocabulary)
                ?.let { return result(it.rows, it.validate) }
            val syntax = if (!member && vocabulary === modern && caret - start in 1..80)
                document.analysis else null
            val locals = if (syntax != null || explicit && !member && start == caret && vocabulary === modern)
                ScopeCompletion.rows(syntax, document, start, caret, explicit, catalog, syncUi) else emptyList()
            val alias = if (syntax != null && caret - start >= 2) syncAlias(text, start, caret, syncUi) else null
            if (locals.isNotEmpty() || alias != null) {
                val extra = vocabulary.complete(text, caret)?.let { words(it) }.orEmpty()
                return result((locals + listOfNotNull(alias) + extra).distinctBy { it.label },
                    checked(if (java.isInitialized()) java.value.validate else null))
            }
            val layout = root.isNotEmpty() && LayoutAssistance.layoutFile(path)
            EditorCompletion.complete(text, caret, vocabulary, sample, catalog, syncUi, layout, types)?.let { completion ->
                if (project?.used == true) {
                    val dependency = java.value
                    return result(suggestions(completion, caret, java = dependency), checked(types?.check(null)))
                }
                val dependency = if (completion.javaBridge || java.isInitialized()) java.value else null
                val metadata = if (syncUi.isInitialized() && syncUi.value) null else dependency
                return result(suggestions(completion, caret, java = metadata), types?.check(dependency?.validate) ?: dependency?.validate)
            }
            vocabulary.complete(text, caret)?.let { choices ->
                if (choices.owner != null && choices.owner in ApplicationNames.nativePage) {
                    if (!syncUi.value || text.getOrNull(start - 1) != '.') return null
                    return result(words(choices), java.value.validate)
                }
                val dependency = if (choices.owner == "java") java.value else null
                return result(words(choices, dependency), dependency?.validate)
            }
            if (afterQuote) null else imports.completeClass(text, caret, ::projectMatches)?.let { classes(it, false) }
        } catch (_: Exception) { null }
        catch (_: StackOverflowError) { null }
    }

    private fun hookRow(hook: ApplicationNames.SyncHook, edit: Replacement? = null) =
        Row(hook.signature, if (edit == null) "signature" else "function", hook.detail, replacement = edit)

    private fun syncAlias(text: String, start: Int, caret: Int, sync: Lazy<Boolean>): Row? {
        val prefix = text.substring(start, caret)
        val name = ApplicationNames.nativePage.firstOrNull { it.startsWith(prefix) } ?: return null
        if (!sync.value) return null
        val sample = text.replaceRange(start, caret, name)
        val tokens = LuaBufferTokens.read(sample)
        val i = tokens.indexOfFirst { it.start == start && it.kind == "name" && it.text == name }
        if (i < 0 || tokens.getOrNull(i - 1)?.text in setOf("local", "function")) return null
        val end = start + name.length
        val syntax = LuaCompletionSyntax.parse(tokens, sample.substring(end).isBlank(), end)
        if (!LuaJavaReceiver(syntax.tokens, syntax.scopes, reflection).hostGlobal(i)) return null
        val call = name == "loadlayout"
        val insert = if (call && tokens.getOrNull(i + 1)?.text != "(") "$name()" else name
        if (insert == prefix) return null
        val label = if (call) NativeCompletionCatalog.signatures.getValue("ui").getValue(name) else name
        val detail = when (name) {
            "loadlayout" -> NativeCompletionCatalog.detail("ui", name)
            "screen" -> "原生页面与工具栏"
            "theme" -> "原生页面主题与颜色"
            "window" -> "窗口尺寸、系统栏与输入法遮挡"
            else -> "android.app.Activity（同步原生页）"
        }
        return Row(label, if (call) "method" else "name", detail,
            valueType = if (name == "activity") "android.app.Activity" else null,
            replacement = Replacement(start, caret, insert, start + insert.length - if (insert != name) 1 else 0))
    }

    private fun suggestions(result: EditorCompletion.Result, caret: Int, origin: String? = null,
                            java: ProjectJavaHints? = null) =
        result.rows.map { item ->
            val kind = origin ?: when {
                item.insert == null -> "signature"
                '(' in item.label -> "method"
                else -> "field"
            }
            val edit = item.insert?.let { insert ->
                Replacement(result.start, caret, insert, result.start + (item.caret ?: insert.length))
            }
            val detail = when {
                java == null -> item.detail
                result.javaBridge -> java.detail
                else -> item.detail + "　" + java.detail
            }
            Row(item.label, kind, detail, item.index, item.active, replacement = edit)
        }

    private fun words(choices: EditorVocabulary.Choices, java: ProjectJavaHints? = null): List<Row> {
        val name = choices.owner.orEmpty()
        return choices.names.map { insert ->
            val signature = NativeCompletionCatalog.signatures[name]?.get(insert.removeSuffix("()"))
            val inside = insert.endsWith("()") && signature != null && !signature.endsWith("()")
            val after = choices.start + insert.length - if (inside) 1 else 0
            val kind = if (signature != null) "method" else if (name.isNotEmpty()) "field" else "name"
            val detail = java?.detail ?: NativeCompletionCatalog.detail(name, insert.removeSuffix("()"))
            Row(signature ?: insert, kind, detail,
                replacement = Replacement(choices.start, choices.end, insert, after))
        }
    }

    private fun symbol(text: String, caret: Int, syntax: ModernLua.Result?, catalog: JavaCatalog, syncUi: Lazy<Boolean>): Row? {
        val info = LuaSymbolHints.lookup(text, caret)
        if (syntax == null) return info?.let {
            local(it.name, it.line, it.role, it.type, it.source, it.editable)
        }
        val symbol = syntax.semanticModel?.symbolAt(caret) ?: return null
        if (symbol.name.length > EditorDiagnostics.MAX_SYMBOL) return null
        // Projected hints can describe a symbol, but only original text can authorize rename.
        val proven = (info ?: LuaSymbolHints.lookup(syntax.editorText, caret))?.takeIf {
            it.name == symbol.name && it.line == symbol.line && it.role == symbol.role
        }
        val type = JavaLocalTypes(text, syntax, catalog, syncUi).type(symbol) ?: proven?.type
        return local(symbol.name, symbol.line, symbol.role, type, proven?.source,
            proven != null && proven === info && proven.editable)
    }

    private fun local(name: String, line: Int, role: String, type: String?, source: String?, editable: Boolean): Row {
        val usage = when (role) {
            "W" -> "写入，"
            "R/W" -> "读写，"
            "R" -> "读取，"
            else -> ""
        }
        return Row(name, "local", "${usage}第 ${line} 行声明", valueType = type, source = source, role = role, line = line,
            action = if (editable) "rename" else null)
    }
}
