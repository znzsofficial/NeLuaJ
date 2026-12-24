package com.nekolaska.editor

import com.nekolaska.language.ApplicationModules
import com.nekolaska.language.ModernLua
import com.nekolaska.language.ModuleContracts
import com.nekolaska.language.NeLuaSource
import com.nekolaska.layout.LayoutSpec.Property
import java.io.File

/** Compact per-module facts. Never cache a disk observation, project decision,
 * resource lookup, AST, IR, or generated source map. All paths are project-relative. */
internal class ProjectAnalysis {
    class Reference(val property: Property, val value: String, val line: Int)
    class Facts(
        val checked: LuaLocalLowering.Result,
        val imports: List<ApplicationModules.Import>?,
        val references: List<Reference>,
        val warnings: List<String>,
        val contracts: ModuleContracts.Contribution?,
        val issues: List<ModernLua.Issue> = emptyList(),
        val widgets: Map<String, com.nekolaska.layout.LayoutSpec.Kind>? = null,
        val views: List<ViewReferences.Use> = emptyList(),
        val runtimeUses: List<RuntimeReferences.Use> = emptyList()
    )

    // Retain only the latest exact text of each module in one workspace.
    // Concurrent misses can compute independently. A late result may not replace
    // the newer version, nor populate the cache after a workspace change.
    private class Slot(val source: String, val advice: Boolean, val used: AnalysisInputs.Dependencies?) {
        @Volatile var facts: Facts? = null
    }
    private var root: File? = null
    private val slots = LinkedHashMap<String, Slot>(16, 0.75f, true)
    private var units = 0

    fun read(project: File, path: String, source: String, advice: Boolean, direct: Boolean,
             context: EditorChecks.Project? = null, inputs: AnalysisInputs? = null,
             stats: NeLuaProject.CheckStats? = null): Facts {
        if (advice && context != null && inputs == null) return analyze(path, source, true, direct, context)
        if (!direct) return analyze(path, source, advice, false)
        val previous = synchronized(slots) { if (root == project) slots[path] else null }
        if (previous != null && previous.source == source && (previous.advice || !advice)) {
            previous.facts?.let { facts ->
                if (!advice || (if (inputs == null) previous.used == null else previous.used?.matches(inputs) == true))
                    return facts
            }
        }
        val used = if (advice && inputs != null) AnalysisInputs.Dependencies() else null
        val slot = synchronized(slots) {
            if (root != project) {
                slots.clear()
                units = 0
                root = project
            }
            val old = slots[path]
            if (root == project && old !== previous) return@synchronized null
            if (old != null) {
                units -= old.source.length
                slots.remove(path)
            }
            if (source.length > MAX_FILE) null else {
                while (slots.size >= MAX_MODULES || units + source.length > MAX_TOTAL) {
                    units -= slots.remove(slots.keys.first())!!.source.length
                }
                units += source.length
                Slot(source, advice, used).also { slots[path] = it }
            }
        }
        stats?.analyzed?.add(path)
        val facts = analyze(path, source, advice, true, context, inputs, used)
        if (slot != null) synchronized(slots) {
            if (slots[path] === slot) {
                if (facts.checked.status == LuaLocalLowering.Status.OK && facts.imports != null &&
                    facts.imports.size <= 128 && facts.references.size <= 256 && facts.contracts?.cacheable != false &&
                    used?.retain != false && facts.warnings.sumOf { it.length } <= 8192) slot.facts = facts
                else units -= slots.remove(path)!!.source.length
            }
        }
        return facts
    }

    private fun analyze(path: String, source: String, advice: Boolean, direct: Boolean,
                        context: EditorChecks.Project? = null, inputs: AnalysisInputs? = null,
                        used: AnalysisInputs.Dependencies? = null): Facts {
        val indexed = if (advice) ModuleContracts.Contribution.analyze(path, source) else null
        val modern = indexed?.first ?: NeLuaSource.analyze(source)
        val checked = if (direct || modern.issues.isNotEmpty())
            LuaLocalLowering.check(source, LuaLocalLowering.Dialect.APPLICATION, modern)
            else LuaLocalLowering.lower(source, LuaLocalLowering.Dialect.APPLICATION, modern)
        if (modern.issues.isNotEmpty())
            return Facts(checked, null, emptyList(), emptyList(), null, modern.issues)
        val refs = mutableListOf<Reference>()
        val widgets = if (path.startsWith("res/layout/")) modern.parsed?.let { parsed ->
            LayoutAssistance.references(parsed, advice) { property, value, line ->
                refs.add(Reference(property, value, line))
            }
        } else null
        val warnings = if (!advice) emptyList() else {
            val findings = if (inputs != null && used != null && context != null)
                EditorChecks.frozen(source, modern, context, path, inputs, used)
            else EditorChecks.inspect(source, modern, context, context?.root?.resolve(path)?.path.orEmpty())
            findings.take(32).map { "$path:${NeLuaSource.line(source, it.start)}：${it.message}" }
        }
        val imports = try {
            modern.parsed?.let(ApplicationModules::imports) ?: ApplicationModules.imports(source)
        } catch (_: IllegalStateException) { null }
        val views = if (advice && modern.parsed != null) ViewReferences.collect(source) else emptyList()
        val runtimeUses = if (advice) modern.parsed?.let(RuntimeReferences::collect).orEmpty() else emptyList()
        return Facts(checked, imports, refs, warnings, indexed?.second,
            widgets = widgets, views = views, runtimeUses = runtimeUses)
    }

    private companion object {
        const val MAX_MODULES = ApplicationModules.MAX_MODULES
        const val MAX_FILE = com.nekolaska.language.LuaLexer.MAX_BYTES
        const val MAX_TOTAL = ApplicationModules.MAX_BYTES
    }
}
