package com.nekolaska.editor

import com.nekolaska.config.LibraryIndex
import com.nekolaska.config.ProjectClasses
import com.nekolaska.io.FileMutationEngine
import com.nekolaska.language.RunSnapshot
import com.nekolaska.layout.LayoutClass
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS

/** Query-local dependency tracking. One weak library inventory per Java
 * receiver chain, then a byte-version check immediately before insertion. */
internal class ProjectJavaMembers(
    private val root: String, private val current: String, private val overlays: Map<File, String>,
    private val config: Lazy<ProjectJavaHints>, private val trackDefinitions: Boolean = false,
    private val frozen: AnalysisInputs? = null, private val dependencies: AnalysisInputs.Dependencies? = null
) {
    private data class Declaration(val member: JavaSourceDeclarations.Member, val target: LuaDefinitions.Target)
    private val declarations = mutableMapOf<String, List<Declaration>>()

    fun definition(owner: String, member: JavaCatalog.Member, static: Boolean, constructor: Boolean): LuaDefinitions.Target? {
        val key = if (constructor) "<init>" else member.name
        return declarations[owner]?.singleOrNull {
            it.member.name == key && it.member.static == (!constructor && static) && it.member.params == member.parameters
        }?.target
    }
    private val versions = linkedMapOf<File, String>()
    private val liveRows = mutableMapOf<String, List<JavaSourceDeclarations.Member>>()
    private var remaining = RunSnapshot.TOTAL_JAVA
    private val libraries by lazy(LazyThreadSafetyMode.NONE) {
        if (LuaDefinitions.inProject(root, current)) LibraryCache.load(File(root)) else null
    }
    private val libraryClasses = mutableSetOf<String>()
    private val resources by lazy(LazyThreadSafetyMode.NONE) {
        config.value.config?.let { ProjectR.read(File(root), it.packageName + ".R", overlays, libraries) }
    }
    private var resourceOwner: ProjectR? = null
    val used get() = versions.isNotEmpty() || libraryClasses.isNotEmpty() || resourceOwner != null
    fun resourceGroup(name: String) = resourceOwner?.name == name || dependencies?.classes?.get(name)?.resourceGroup == true

    private fun source(file: File, drafts: Map<File, String>): LuaDefinitions.Source? {
        if (Thread.currentThread().isInterrupted || !LuaDefinitions.inProject(root, current)) return null
        val base = File(root).toPath()
        val path = file.toPath()
        if (!path.startsWith(base) || !Files.isRegularFile(path, NOFOLLOW_LINKS) ||
            generateSequence(path) { it.parent }.takeWhile { it != base }.any { Files.isSymbolicLink(it) } ||
            path.toRealPath() != base.toRealPath().resolve(base.relativize(path))) return null
        return LuaDefinitions.read(file, RunSnapshot.JAVA_FILE_BYTES, drafts)
    }

    fun read(name: String): List<JavaSourceDeclarations.Member> {
        if (!ProjectClasses.accepts(name)) return emptyList()
        if (frozen != null) return observed(name).source
        val rows = liveRows.getOrPut(name) { readLive(name) }
        dependencies?.classes?.put(name, AnalysisInputs.ClassFacts(rows, null, resourceOwner?.name == name))
        return rows
    }

    private fun readLive(name: String): List<JavaSourceDeclarations.Member> {
        val index = libraries
        if (name.substringBefore('$').endsWith(".R") && name.substringBefore('$') == resources?.name) {
            val symbols = requireNotNull(resources)
            resourceOwner = symbols
            return symbols.members(name)
        }
        if (index != null && name in index.names()) return emptyList()
        val relative = "java/" + name.replace('.', '/') + ".java"
        if (ProjectJavaHints.primary(relative) != name) return emptyList()
        if (versions.size >= RunSnapshot.JAVA_FILES || remaining <= 0) {
            dependencies?.complete = false
            return emptyList()
        }
        val file = File(root, relative)
        val source = source(file, overlays) ?: return emptyList()
        if (source.bytes > remaining) {
            dependencies?.complete = false
            return emptyList()
        }
        remaining -= source.bytes
        versions[file] = source.version
        if (!trackDefinitions) return JavaSourceDeclarations.signatures(source.text, name)
        val positions = mutableListOf<Declaration>()
        val rows = JavaSourceDeclarations.read(source.text, name) { member, offset ->
            positions.add(Declaration(member, LuaDefinitions.Target(file.path, offset, source.version)))
        }
        if (rows.isNotEmpty()) declarations[name] = positions
        return rows
    }

    private fun collision(name: String): Boolean {
        val relative = "java/" + name.substringBefore('$').replace('.', '/') + ".java"
        return !Files.notExists(FileMutationEngine.path(File(root, relative).path), NOFOLLOW_LINKS)
    }

    data class Indexed(val type: LibraryIndex.Type, val members: List<LibraryIndex.Member>,
                  val externalParents: List<String>)

    private fun observed(name: String) = requireNotNull(frozen).lookup(name).also { dependencies?.classes?.put(name, it) }

    private val indexed = mutableMapOf<String, Indexed?>()

    fun lookup(name: String): AnalysisInputs.ClassFacts {
        val type = library(name)
        return if (type != null) AnalysisInputs.ClassFacts(emptyList(), type)
            else AnalysisInputs.ClassFacts(read(name), null, resourceGroup(name))
    }

    fun library(name: String): Indexed? {
        if (!ProjectClasses.accepts(name)) return null
        if (frozen != null) return observed(name).library
        val result = liveLibrary(name)
        dependencies?.classes?.getOrPut(name) { AnalysisInputs.ClassFacts(emptyList(), result) }
        return result
    }

    private fun liveLibrary(name: String): Indexed? {
        if (name in indexed) return indexed[name]
        val index = libraries ?: return null
        val type = index.types()[name] ?: return null
        val parents = index.supertypes(name)
        for (owner in listOf(name) + parents) {
            if (Thread.currentThread().isInterrupted) return null
            if (owner !in index.names() || owner in libraryClasses) continue
            if (collision(owner)) {
                indexed[name] = null
                return null
            }
            libraryClasses.add(owner)
        }
        val external = parents.filter { it !in index.names() && it != "java.lang.Object" }
        return Indexed(type, index.members(name, EditorCompletion.MAX_CHOICES), external)
            .also { indexed[name] = it }
    }

    /** NativeWidget requires a public concrete class with an exact Context constructor.
     * Follow only the superclass edge, never an interface that happens to look like a View. */
    fun widget(name: String): LayoutClass? {
        if (!ProjectClasses.accepts(name) || !config.value.syncUi || config.value.config?.trustedJava != true)
            return null
        val index = libraries ?: return null
        val type = index.types()[name] ?: return null
        if (type.members().none { it.name() == "<init>" && it.parameters() == listOf("android.content.Context") })
            return null
        val base = index.externalSuperclass(name) ?: return null
        if (!config.value.profile.allowsClass(base)) return null
        val widget = LayoutClass.resolve(base) ?: return null
        if (library(name) == null) return null
        return widget.subclass(name)
    }

    fun validate(drafts: Map<File, String>): Boolean {
        if (!versions.all { (file, version) -> source(file, drafts)?.version == version }) return false
        resourceOwner?.let { return it.validate(drafts) }
        if (libraryClasses.isEmpty()) {
            val now = LibraryCache.load(File(root)) ?: return true
            return versions.keys.none { file ->
                ProjectJavaHints.primary(file.relativeTo(File(root)).invariantSeparatorsPath) in now.names()
            }
        }
        return LuaDefinitions.inProject(root, current) && libraryClasses.none(::collision) &&
            LibraryCache.validate(File(root), libraries ?: return false)
    }
}
