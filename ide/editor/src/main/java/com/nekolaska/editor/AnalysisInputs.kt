package com.nekolaska.editor

import com.nekolaska.config.LibraryIndex
import com.nekolaska.config.ProjectConfig
import com.nekolaska.layout.RuntimeProfile

/** One verified inventory per explicit check. Only detached signatures enter module slots. */
internal class AnalysisInputs(val config: ProjectConfig?, private val java: Map<String, String>,
                              private val index: LibraryIndex?, files: Map<String, ByteArray> = emptyMap(),
                              symbols: Set<ProjectR.Symbol> = emptySet()) {
    val profile = config?.runtime ?: RuntimeProfile.LITE
    val syncUi = config?.experimentalSyncUi == true
    data class ClassFacts(val source: List<JavaSourceDeclarations.Member>, val library: ProjectJavaMembers.Indexed?,
                          val resourceGroup: Boolean = false)
    private val owner = config?.packageName?.plus(".R")
    private val resources by lazy {
        if (owner == null || "java/${owner.replace('.', '/')}.java" in java || index?.names()?.contains(owner) == true) null
        else ProjectR.frozen(owner, files, symbols)
    }
    private val classes = mutableMapOf<String, ClassFacts>()

    fun lookup(name: String): ClassFacts = classes.getOrPut(name) {
        val type = index?.types()?.get(name)
        if (type != null && index != null) {
            val external = index.supertypes(name).filter { it !in index.names() && it != "java.lang.Object" }
            ClassFacts(emptyList(), ProjectJavaMembers.Indexed(type, index.members(name, EditorCompletion.MAX_CHOICES), external))
        } else {
            if (owner == name.substringBefore('$')) resources?.let {
                return@getOrPut ClassFacts(it.members(name), null, name == owner)
            }
            val text = java["java/${name.replace('.', '/')}.java"]
            ClassFacts(if (text == null) emptyList() else JavaSourceDeclarations.signatures(text, name), null)
        }
    }

    class Dependencies {
        val classes = mutableMapOf<String, ClassFacts>()
        val visibility = mutableMapOf<String, Boolean>()
        var syncUi: Boolean? = null
        var complete = true
        val retain get() = complete && classes.size + visibility.size <= 128 &&
            classes.values.sumOf { it.source.size + (it.library?.members?.size ?: 0) } <= 2048

        fun matches(next: AnalysisInputs) = try { matches(next.profile, next.syncUi, next::lookup) }
            catch (e: java.util.concurrent.CancellationException) { throw e }
            catch (_: Exception) { false }

        fun matches(profile: RuntimeProfile, sync: Boolean, lookup: (String) -> ClassFacts) =
            complete && (syncUi == null || syncUi == sync) &&
            visibility.all { (name, visible) -> profile.allowsClass(name) == visible } &&
            classes.all { (name, previous) -> previous == lookup(name) }

        fun copyFrom(other: Dependencies) {
            classes.putAll(other.classes)
            visibility.putAll(other.visibility)
            syncUi = other.syncUi
        }
    }
}
