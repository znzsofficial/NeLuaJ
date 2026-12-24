package com.nekolaska.editor

import com.nekolaska.config.ProjectConfig
import com.nekolaska.config.ProjectClasses
import com.nekolaska.config.LibraryIndex
import com.nekolaska.language.RunSnapshot
import com.nekolaska.layout.RuntimeProfile
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS

/** A query-local snapshot. Runtime visibility and Java authorization are separate:
 * a disabled bridge still permits discovery of the selected runtime's API. */
internal class ProjectJavaHints private constructor(
    val config: ProjectConfig?,
    val validate: ((Map<File, String>) -> Boolean)?
) {
    val profile = config?.runtime ?: RuntimeProfile.LITE
    val syncUi = config?.experimentalSyncUi == true
    val detail = "Java " + profile.id + if (config?.trustedJava == true) "" else "，需启用 trustedJava"

    /** Only used while choosing an import. Keep source names and library
     * versions separate so insertion checks both the origin and the bytes. */
    internal class Imports(private val root: String, private val path: String, val sources: Set<String>,
                           private val index: LibraryIndex?) {
        // Import declarations bind a simple Lua identifier. Nested binary names
        // still participate in receiver chains, but cannot be bound as Foo$Bar.
        val names = if (index == null) sources else
            (sources - index.names()) + index.types().keys.filter { '$' !in it && it !in sources }

        fun nestedLibraryType(name: String) = '$' in name && name.substringBefore('$') !in sources &&
            index?.types()?.containsKey(name) == true

        fun resources(config: ProjectConfig?, drafts: Map<File, String>): ProjectR? {
            val name = (config?.packageName ?: return null) + ".R"
            if (name in sources || name in names) return null
            return ProjectR.read(File(root), name, drafts, index)
        }

        fun validate(): Boolean {
            if (sourceNames(root, path) != sources) return false
            if (index != null) return LibraryCache.validate(File(root), index)
            return !LuaDefinitions.inProject(root, path) || LibraryCache.load(File(root)) == null
        }
    }

    companion object {
        fun frozen(config: ProjectConfig?) = ProjectJavaHints(config, null)
        // The compiler requires one primary class matching the source path. These
        // names are suggestions only; never resolve or execute project classes here.
        fun primary(path: String): String? = if (RunSnapshot.javaSource(path))
            path.removePrefix("java/").removeSuffix(".java").replace('/', '.').takeIf(ProjectClasses::accepts)
            else null

        fun imports(root: String, path: String): Imports {
            val library = if (LuaDefinitions.inProject(root, path)) LibraryCache.load(File(root)) else null
            return Imports(root, path, sourceNames(root, path), library)
        }

        private fun sourceNames(root: String, path: String): Set<String> {
            if (root.isEmpty() || !LuaDefinitions.inProject(root, path)) return emptySet()
            val base = File(root).toPath()
            val dirs = ArrayDeque<java.nio.file.Path>()
            dirs.add(base.resolve("java"))
            val names = sortedSetOf<String>()
            var visited = 0
            return try {
                while (dirs.isNotEmpty()) {
                    val dir = dirs.removeFirst()
                    if (!Files.isDirectory(dir, NOFOLLOW_LINKS)) continue
                    Files.newDirectoryStream(dir).use { entries ->
                        for (entry in entries) {
                            if (++visited > 512) return emptySet()
                            if (Files.isDirectory(entry, NOFOLLOW_LINKS)) dirs.add(entry)
                            else if (Files.isRegularFile(entry, NOFOLLOW_LINKS))
                                primary(base.relativize(entry).toFile().invariantSeparatorsPath)?.let(names::add)
                            if (names.size > RunSnapshot.JAVA_FILES) return emptySet()
                        }
                    }
                }
                names
            } catch (_: Exception) { emptySet() }
        }

        fun read(root: String, path: String, text: String, drafts: Map<File, String>): ProjectJavaHints {
            val fallback = ProjectJavaHints(null, null)
            if (root.isEmpty() || !LuaDefinitions.inProject(root, path)) return fallback
            val file = File(root, "nelua.json")
            fun source(overlays: Map<File, String>): LuaDefinitions.Source? {
                require(LuaDefinitions.consistent(File(path), text, overlays))
                if (Files.notExists(file.toPath(), NOFOLLOW_LINKS) && file !in overlays) return null
                return requireNotNull(LuaDefinitions.read(file, ProjectConfig.MAX_BYTES, overlays))
            }
            val input = try { source(drafts) } catch (_: Exception) { return fallback }
            val config = try { input?.let { ProjectConfig.parse(it.text) } }
                catch (_: IllegalArgumentException) { null }
            val version = input?.version
            return ProjectJavaHints(config) {
                LuaDefinitions.inProject(root, path) && source(it)?.version == version
            }
        }
    }
}
