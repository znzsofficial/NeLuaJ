package com.nekolaska.editor

import com.nekolaska.config.ProjectConfig
import com.nekolaska.config.ProjectLibraries
import com.nekolaska.io.FileMutationEngine
import com.nekolaska.language.RunSnapshot
import com.nekolaska.layout.ResourceArchive
import com.nekolaska.layout.ResourceCatalog
import java.io.File

/** Binary compiler inputs and detached, verified AAR resources. Drop class bytes after preflight. */
internal class LibraryInputs private constructor(
    val files: Map<String, ByteArray>, val names: Set<String>,
    val assets: Map<String, ByteArray>, val resources: Map<String, ByteArray>,
    val links: List<LibraryLink>, val indexWarning: String?, val index: com.nekolaska.config.LibraryIndex?,
    val symbols: Set<ProjectR.Symbol>
) {
    companion object {
        fun read(files: Map<String, File>, versions: MutableMap<File, String>,
                 javaNames: Set<String>, assets: Map<String, ByteArray>,
                 resources: Map<String, ByteArray>, config: ProjectConfig, indexRequested: Boolean = false): LibraryInputs {
            require(files.size <= RunSnapshot.LIBRARIES) { "本地库超过 ${RunSnapshot.LIBRARIES} 个" }
            var left = RunSnapshot.LIBRARY_TOTAL
            val bytes = files.mapValues { (name, file) ->
                val limit = minOf(left, RunSnapshot.LIBRARY_LIMIT)
                require(file.length() in 1L..limit.toLong()) { "$name：本地库为空、单文件超过 4 MiB 或合计超过 8 MiB" }
                val observed = FileMutationEngine.inspect(file.path, null, limit, allowDirectory = false)
                val data = requireNotNull(observed.bytes) { "$name：无法读取本地库" }
                versions[file] = observed.version
                left -= data.size
                data
            }
            val contents = ProjectLibraries.read(bytes) { Thread.currentThread().isInterrupted }
            contents.manifest().check(config.minSdk, config.permissions)
            val classes = contents.classes().keys.toSet()
            val collision = classes.firstOrNull { it in javaNames }
            require(collision == null) { "本地库和工程 Java 源码重复定义 $collision" }
            val extra = contents.assets()
            val tables = contents.resources()
            val paths = (assets.keys + resources.keys).mapTo(hashSetOf()) { it.lowercase() }
            for (key in extra.keys + tables.keys) {
                require(paths.add(key.lowercase())) { "本地库与工程资源路径冲突：$key" }
            }
            for (key in paths) {
                var slash = key.lastIndexOf('/')
                while (slash > 0) {
                    require(key.substring(0, slash) !in paths) { "本地库资源与文件目录冲突：$key" }
                    slash = key.lastIndexOf('/', slash - 1)
                }
            }
            for ((key, data) in extra) {
                require(key.startsWith("assets/") && RunSnapshot.asset(key) &&
                    !key.equals("assets/" + ResourceArchive.NAME, true) && data.size <= RunSnapshot.ASSET_BYTES) {
                    "本地库资源路径或大小无效：$key"
                }
            }
            require(assets.size + extra.size <= RunSnapshot.ASSETS &&
                assets.values.sumOf { it.size } + extra.values.sumOf { it.size } <= RunSnapshot.TOTAL_ASSETS) {
                "合并本地库后工程资源超过数量或大小限制"
            }
            require(resources.size + tables.size <= ResourceArchive.MAX_FILES &&
                tables.keys.all(ResourceCatalog::accepts) &&
                resources.values.sumOf { it.size } + tables.values.sumOf { it.size } <= ResourceCatalog.MAX_TOTAL) {
                "合并本地库后资源表无效或超限"
            }
            var warning: String? = null
            var verified: com.nekolaska.config.LibraryIndex? = null
            var symbols = emptySet<ProjectR.Symbol>()
            val links = if (!indexRequested || classes.isEmpty() && contents.androidResources().isEmpty()) emptyList() else try {
                val root = files.values.first().parentFile!!.parentFile!!
                val index = LibraryCache.index(root, contents, files.mapValues { versions.getValue(it.value) }) { symbols = it }
                LibraryLink.inspect(index, javaNames).also { verified = index }
            } catch (cancelled: java.util.concurrent.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                warning = "无法检查本地库的静态引用：${failure.message.orEmpty().take(180)}"
                emptyList()
            }
            return LibraryInputs(bytes, classes, extra, tables, links, warning, verified, symbols)
        }
    }
}
