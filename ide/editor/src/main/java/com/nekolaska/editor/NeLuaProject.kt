package com.nekolaska.editor

import com.nekolaska.config.ProjectConfig
import com.nekolaska.rules.DrawViewContract
import com.nekolaska.io.EditorDocumentTree
import com.nekolaska.io.EditorDocuments
import com.nekolaska.io.FileMutationEngine
import com.nekolaska.io.ProjectEntryNames
import com.nekolaska.language.RunSnapshot
import com.nekolaska.layout.ResourceArchive
import com.nekolaska.layout.ResourceCatalog
import com.nekolaska.layout.RuntimeProfile
import com.nekolaska.language.ApplicationGraph
import com.nekolaska.language.ApplicationModules
import com.nekolaska.language.LuaLexer
import com.nekolaska.language.NeLuaSource
import com.nekolaska.language.ModuleContracts
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption

/** Explicit, read-only APPLICATION preflight. Run on the editor IO queue, never per keystroke. */
object NeLuaProject {
    private val analysis = ProjectAnalysis()
    internal class CheckStats {
        var inventories = 0
        var verified = 0
        val analyzed = mutableListOf<String>()
    }
    private fun files(root: File, excluded: ((String) -> Unit)? = null): Map<String, File> {
        val dirs = ArrayDeque<File>()
        val result = sortedMapOf<String, File>()
        val names = hashSetOf<String>()
        dirs.add(root)
        var modules = 0
        var javaFiles = 0
        var libraries = 0
        var locks = 0
        var androidFiles = 0
        var resources = 0
        var entries = 0
        while (dirs.isNotEmpty()) {
            val dir = dirs.removeFirst()
            require(!Files.isSymbolicLink(dir.toPath()) && dir.toPath().toRealPath() ==
                root.toPath().toRealPath().resolve(dir.relativeTo(root).path)) { "无法确认工程目录" }
            Files.newDirectoryStream(dir.toPath()).use { stream ->
                for (path in stream) {
                    require(++entries <= ApplicationModules.MAX_ENTRIES) { "工程超过目录扫描上限" }
                    require(!Files.isSymbolicLink(path)) { "工程包含链接" }
                    val file = path.toFile()
                    val directory = Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)
                    if (ProjectEntryNames.ignored(file.name, directory)) {
                        excluded?.invoke(file.relativeTo(root).invariantSeparatorsPath)
                        continue
                    }
                    if (file.parentFile == root && file.name == "nelua.json")
                        require(Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) { "nelua.json 需要普通文件" }
                    val name = file.relativeTo(root).invariantSeparatorsPath
                    val lock = name.startsWith("libs/maven-", true) && name.endsWith(".lock", true)
                    if (lock) require(MavenLock.isPath(name) && ++locks <= MavenLock.COUNT &&
                        Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) { "Maven 锁文件无效或超过数量限制：$name" }
                    if (directory) {
                        require(!ProjectResources.source(name)) { "资源表路径无效：$name" }
                        dirs.add(file)
                    } else {
                        if (name.startsWith("libs/", true) && (name.endsWith(".jar", true) || name.endsWith(".aar", true))) {
                            require(RunSnapshot.library(name) && Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                                "本地库需要 libs/名称.jar 或 libs/名称.aar 路径：$name"
                            }
                            require(++libraries <= RunSnapshot.LIBRARIES) { "本地库文件过多：$name" }
                        } else if (RunSnapshot.androidResource(name)) {
                            require(++androidFiles <= RunSnapshot.ANDROID_RESOURCES &&
                                Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) { "Android 资源无效或超过数量限制：$name" }
                        } else if (ProjectResources.source(name)) {
                            require(ResourceCatalog.accepts(name) && Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                                "资源表路径无效：$name"
                            }
                        } else if (name.startsWith("res/") && name.endsWith(".xml", true)) {
                            throw IllegalArgumentException("Android 资源 XML 路径无效：$name")
                        } else if (name == "nelua.json" || name.startsWith("assets/")) {
                            require(!name.equals("assets/" + ResourceArchive.NAME, ignoreCase = true)) {
                                "保留的资源路径：$name"
                            }
                            require(RunSnapshot.asset(name)) { "资源路径无效或与编译产物冲突：$name" }
                            require(++resources <= RunSnapshot.ASSETS) { "资源超过 256 个" }
                            require(Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) { "资源不可用：$name" }
                        } else if (name.startsWith("java/", true) && file.extension.equals("java", true)) {
                            require(RunSnapshot.javaSource(name) && Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                                "Java 源码需要 java/包名/类名.java 路径：$name"
                            }
                            require(++javaFiles <= RunSnapshot.JAVA_FILES) { "Java 源码文件过多：$name" }
                        } else if (file.extension == "lua") {
                            require(++modules <= ApplicationModules.MAX_MODULES) { "模块超过 128 个" }
                            require(LuaDefinitions.inProject(root.path, file.path)) { "模块路径不可用" }
                        } else if (!lock) continue
                        require(names.add(name.lowercase())) { "快照存在大小写冲突：$name" }
                        result[name] = file
                    }
                }
            }
        }
        return result
    }

    @JvmStatic fun check(root: String, path: String, buffer: String): String = try {
        inspect(File(root), File(path), buffer)
    } catch (e: IllegalArgumentException) {
        "检查未完成，" + (e.message ?: "输入无效").take(180)
    } catch (_: Exception) {
        "检查未完成，文件不可读或已改变"
    } catch (_: StackOverflowError) {
        "检查未完成，语法嵌套过深"
    }

    internal data class Snapshot(
        val report: String, val sources: Map<String, String> = emptyMap(),
        val versions: Map<File, String> = emptyMap(), val assets: Map<String, ByteArray> = emptyMap(),
        val configIssue: ConfigIssue? = null,
        val sourceIssue: SourceIssue? = null,
        // Includes the active buffer even when the caller supplied only sibling drafts.
        val inputs: Map<File, String> = emptyMap(),
        val dependencies: DependencyUsage? = null,
        val runtime: RuntimeProfile = RuntimeProfile.LITE
    )

    internal class DependencyUsage(val config: String, val uses: Map<String, List<RuntimeReferences.Use>>,
                                   val javaPaths: Set<String>, val resourcePaths: Set<String>,
                                   val versions: Map<File, String>, val libraryPaths: Set<String>,
                                   val libraryNames: Set<String>, val libraryProblem: String?,
                                   val libraryAssets: Int, val libraryTables: Int, val androidResources: Set<String>,
                                   val libraryLinks: List<LibraryLink>, val pins: Map<String, String> = emptyMap()) {
        val projectNames = javaPaths.mapNotNull(ProjectJavaHints::primary).toSet() + libraryNames
        val javaFiles get() = javaPaths.size
    }

    internal data class ConfigIssue(val line: Int, val version: String?, val message: String, val offset: Int)
    internal data class SourceIssue(val file: File, val offset: Int, val line: Int,
                                   val version: String?, val message: String)

    private fun resource(file: File, limit: Int = RunSnapshot.ASSET_BYTES) =
        FileMutationEngine.inspect(file.path, null, limit, allowDirectory = false)

    private fun freezeJava(files: Map<String, File>, inputs: Map<File, String>,
                           versions: MutableMap<File, String>): Map<String, String> {
        var remaining = RunSnapshot.TOTAL_JAVA
        return files.mapValues { (name, file) ->
            val limit = minOf(remaining, RunSnapshot.JAVA_FILE_BYTES)
            val source = inputs[file] ?: run {
                val disk = resource(file, limit)
                versions[file] = disk.version
                requireNotNull(disk.bytes?.let { FileMutationEngine.decodeUtf8(it) }) {
                    "Java 源码不是 UTF-8 文本或超过大小限制：$name"
                }
            }
            require(source.length <= limit && '\u0000' !in source && !source.startsWith('\u001b') &&
                !source.startsWith("\ufeff\u001b") && Charsets.UTF_8.newEncoder().canEncode(source)) {
                "无效或过大的 Java 源码：$name"
            }
            val bytes = source.toByteArray().size
            require(bytes <= limit) { "Java 源码超过大小限制：$name" }
            remaining -= bytes
            source
        }
    }

    /** A readme can initiate a build. A rejected input must never masquerade as a readme. */
    private fun currentPath(root: File, current: File): String {
        val base = root.toPath()
        val path = current.toPath()
        require(base.isAbsolute && base.normalize() == base && path.normalize() == path && path.startsWith(base)) {
            "当前文件不在工程内"
        }
        val name = current.relativeTo(root).invariantSeparatorsPath
        if (current.extension == "lua") {
            require(LuaDefinitions.inProject(root.path, current.path)) { "当前文件不在工程内" }
        } else {
            require(EditorDocumentTree.allowedPath(name) &&
                Files.isRegularFile(FileMutationEngine.path(current.path), LinkOption.NOFOLLOW_LINKS) &&
                path.toRealPath() == base.toRealPath().resolve(base.relativize(path))) { "当前文本文件不可用" }
        }
        return name
    }

    internal fun inspect(root: File, current: File, buffer: String, beforeVerify: () -> Unit = {}): String =
        snapshot(root, current, buffer, includeAdvice = true, beforeVerify = beforeVerify).report

    internal fun snapshot(root: File, current: File, buffer: String, includeAdvice: Boolean = false,
                          direct: Boolean = false, checkJvmModules: Boolean = direct || includeAdvice,
                          overlays: Map<File, String> = emptyMap(),
                          stats: CheckStats? = null, beforeVerify: () -> Unit = {}): Snapshot {
        val advice = mutableListOf<String>()
        val sources = linkedMapOf<String, String>()
        // Freeze and authorize every editor input before consulting the graph.
        // A tab can override a regular inventory entry, never add a virtual file.
        require(EditorDocuments.fits(overlays, current)) { "编辑快照超过 ${EditorDocuments.MAX_OPEN} 个文件" }
        val inputs = linkedMapOf(current to buffer)
        for ((file, text) in overlays) {
            require(file != current || text == buffer) { "当前文件有两个不同的编辑版本" }
            inputs[file] = text
        }
        val selected = inputs.keys.associateWith { currentPath(root, it) }
        var exclusions = 0
        val reader = FileMutationEngine.FileVersions()
        stats?.let { it.inventories++ }
        val inventory = files(root) { path ->
            if (++exclusions <= 3) advice.add("未纳入快照的私有或临时路径：" + path.take(240))
        }
        if (exclusions > 3) advice.add("另排除 " + (exclusions - 3) + " 项")
        val baselines = mutableMapOf<File, String>()
        for ((file, name) in selected) {
            require(!RunSnapshot.library(name)) { "本地库不能使用文本草稿替换：$name" }
            require(!MavenLock.isPath(name)) { "锁文件不可作为编辑缓冲：$name" }
            val text = inputs.getValue(file)
            require(text.length <= RunSnapshot.ASSET_BYTES && '\u0000' !in text &&
                !text.startsWith('\u001b') && !text.startsWith("\ufeff\u001b")) {
                "编辑内容过大或为二进制：$name"
            }
            if (inventory[name] != file) {
                require(!name.endsWith(".lua", true) && !name.endsWith(".java", true) && !name.equals("nelua.json", true) &&
                    !name.startsWith("assets/", true) && !ProjectResources.source(name.lowercase())) {
                    "当前文件未纳入快照，请检查路径：$name"
                }
                advice.add("$name 不参与构建")
            } else {
                // Guard against disk changes while compiling. These digests must
                // never authorize navigation into different, unsaved source.
                baselines[file] = reader.read(file.path, RunSnapshot.ASSET_BYTES)
            }
        }
        val javaFiles = inventory.filterKeys { RunSnapshot.javaSource(it) }
        val libraries = inventory.filterKeys(RunSnapshot::library)
        val locks = inventory.filterKeys(MavenLock::isPath)
        val androidResources = inventory.filterKeys(RunSnapshot::androidResource)
        val paths = inventory.filterKeys { it !in javaFiles && it !in libraries && it !in locks && it !in androidResources &&
            !RunSnapshot.asset(it) && !ProjectResources.source(it) }
        val assets = linkedMapOf<String, ByteArray>()
        val versions = mutableMapOf<File, String>()
        val graph = ApplicationGraph(paths.keys)
        val refs = linkedMapOf<Pair<com.nekolaska.layout.LayoutSpec.Property, String>, String>()
        val problems = mutableListOf<String>()
        var sourceIssue: SourceIssue? = null
        fun issue(message: String) {
            if (message in problems) return
            if (problems.size < 32) problems.add(message.take(300))
            else if (problems.size == 32) problems.add("…")
        }
        for (problem in graph.problems)
            issue(if (problem.path.isEmpty()) problem.description else "${problem.path}：${problem.description}")
        val sourceBudget = ApplicationGraph.Budget()
        val contracts = if (includeAdvice) ModuleContracts() else null
        val views = if (includeAdvice) ViewReferences.Index() else null
        val runtimeUses = linkedMapOf<String, List<RuntimeReferences.Use>>()
        var count = 0
        var allowance = RunSnapshot.TOTAL_ASSETS
        var configIssue: ConfigIssue? = null
        var configText: String? = null
        var projectConfig: ProjectConfig? = null
        val values = linkedMapOf<String, ByteArray>()
        var remainingValues = ResourceCatalog.MAX_TOTAL
        var androidAllowance = RunSnapshot.ANDROID_RESOURCE_TOTAL
        val androidInputs = linkedMapOf<String, ByteArray>()
        for ((name, file) in inventory) {
            if (name in paths || name in javaFiles || name in libraries || name in locks) continue
            val table = ProjectResources.source(name)
            val android = name in androidResources
            val limit = when {
                android -> minOf(RunSnapshot.ANDROID_RESOURCE_LIMIT, androidAllowance)
                table -> minOf(ResourceCatalog.MAX_FILE, remainingValues)
                name == "nelua.json" -> ProjectConfig.MAX_BYTES
                else -> RunSnapshot.ASSET_BYTES
            }
            val maxBytes = if (android) limit else minOf(limit, allowance)
            val draft = inputs[file]
            val disk = if (draft != null) null else {
                val observed = resource(file, maxBytes)
                versions[file] = observed.version
                requireNotNull(observed.bytes) { "无法读取资源：$name" }
            }
            if (name == "nelua.json") {
                try {
                    val config = if (draft != null) ProjectConfig.parse(draft) else ProjectConfig.parse(requireNotNull(disk))
                    if (includeAdvice) configText = draft ?: requireNotNull(disk).decodeToString()
                    config.checkLibraries(direct && libraries.isNotEmpty())
                    if (libraries.isEmpty() || !direct)
                        config.checkFiles(inventory::containsKey, checkJvmModules, direct && javaFiles.isNotEmpty())
                    projectConfig = config
                } catch (e: ProjectConfig.Invalid) {
                    val at = e.locate(draft ?: requireNotNull(disk).decodeToString())
                    configIssue = ConfigIssue(at.line, versions[file], at.message.take(300), at.start)
                    issue(at.message)
                    continue
                }
            }
            val bytes = disk ?: ProjectResources.encode(name, requireNotNull(draft), maxBytes)
            if (android) {
                require(bytes.isNotEmpty()) { "Android 资源不能为空：$name" }
                androidAllowance -= bytes.size
                androidInputs[name] = bytes
            } else if (table) {
                require(values.size < ResourceArchive.MAX_FILES) { "资源表超过 128 个" }
                remainingValues -= bytes.size
                values[name] = bytes
            } else {
                allowance -= bytes.size
                assets[name] = bytes
            }
        }
        var javaSources = emptyMap<String, String>()
        if (javaFiles.isNotEmpty() && configIssue == null) {
            when {
                !direct -> issue("Java 源码仅支持新版 IDE 的工程编译入口")
                projectConfig == null -> issue("工程含 Java 源码，缺少 nelua.json，无法确认 trustedJava")
                else -> {
                    javaSources = freezeJava(javaFiles, inputs, versions)
                    advice.add("已收集 ${javaFiles.size} 个 Java 文件，运行或打包时执行 Java 编译检查")
                }
            }
        }
        val projectTables = values.keys.toSet()
        var libraryProblem: String? = null
        val local = if (libraries.isEmpty() || configIssue != null) null else try {
            require(direct) { "本地库仅支持新版 IDE 的工程编译入口" }
            require(projectConfig != null) { "工程含本地库，缺少 nelua.json，无法确认 trustedJava" }
            LibraryInputs.read(libraries, versions, javaFiles.keys.mapNotNull(ProjectJavaHints::primary).toSet(),
                assets, values, projectConfig, indexRequested = includeAdvice).also {
                assets.putAll(it.assets)
                values.putAll(it.resources)
                allowance -= it.assets.values.sumOf { data -> data.size }
                advice.add("本地库 ${it.files.size} 个，${it.names.size} 个类，${it.assets.size} 份资产，${it.resources.size} 份资源表")
            }
        } catch (cancelled: java.util.concurrent.CancellationException) {
            throw cancelled
        } catch (bad: Exception) {
            libraryProblem = "本地库检查失败：${bad.message ?: "无法读取库文件"}".take(300)
            issue(libraryProblem)
            null
        }
        val context = if (includeAdvice && direct) EditorChecks.Project(root, inputs) else null
        val analysisInputs = if (context != null) AnalysisInputs(projectConfig, javaSources, local?.index,
            androidInputs, local?.symbols.orEmpty()) else null
        for ((name, path) in graph.modules) {
            val file = paths.getValue(path)
            val source = inputs[file] ?: run {
                val snapshot = LuaDefinitions.read(file, LuaLexer.MAX_BYTES) ?: error("Unavailable")
                versions[file] = snapshot.version
                snapshot.text
            }
            require(sourceBudget.take(source)) { "$path：文件编码无效、单个模块超过 128 KiB 或工程源码超过 2 MiB" }
            fun diagnostic(offset: Int, message: String) {
                val line = NeLuaSource.line(source, offset)
                if (sourceIssue == null && offset in 0..source.length && problems.size < 32)
                    sourceIssue = SourceIssue(file, offset, line, versions[file], message.take(300))
                issue("$path:$line：$message")
            }
            if (path == "main.lua" && configIssue == null) {
                try {
                    val view = DrawViewContract.declaration(source, projectConfig?.trustedJava == true,
                        projectConfig?.experimentalSyncUi == true)
                    if (view != null) {
                        if (!direct) diagnostic(0, "自定义 View 仅支持新版 IDE 的工程编译入口")
                        else if (view in local?.names.orEmpty() || "java/${view.replace('.', '/')}.java" in javaFiles)
                            diagnostic(0, "自定义 View 与工程类重名 $view")
                        else if (includeAdvice) advice.add("自定义 View $view：构建时生成并通过 D8 装载")
                    }
                } catch (invalid: IllegalArgumentException) {
                    diagnostic(0, invalid.message ?: "自定义 View 声明无效")
                }
            }
            val facts = analysis.read(root, path, source, includeAdvice, direct, context, analysisInputs, stats)
            views?.add(name, path, facts)
            if (includeAdvice && facts.runtimeUses.isNotEmpty()) runtimeUses[path] = facts.runtimeUses
            if (contracts != null) facts.contracts?.link(contracts)
            if (facts.issues.isNotEmpty()) {
                for (item in facts.issues) diagnostic(item.offset, item.message)
                continue
            }
            for (ref in facts.references) {
                refs.putIfAbsent(ref.property to ref.value, "$path:${ref.line}")
            }
            val checked = facts.checked
            val failure = checked.issue
            if (checked.status == LuaLocalLowering.Status.OK)
                sources[path] = if (direct) source else requireNotNull(checked.code)
            else if (failure != null) diagnostic(failure.offset, failure.message)
            else issue("$path：APPLICATION ${checked.status}")
            // Keep optional analysis off the launch and pack paths.
            if (includeAdvice && advice.size < 32) advice.addAll(facts.warnings.take(32 - advice.size))
            val imports = facts.imports
            if (imports == null) {
                issue("$path：无法完成静态解析")
                continue
            }
            for ((module, _, offset) in imports) {
                count++
                val problem = graph.dependency(module)
                if (problem != null) diagnostic(offset, problem.description)
            }
        }
        if (problems.isEmpty() && contracts != null) advice.addAll(contracts.warnings(32 - advice.size))
        sources.putAll(javaSources)
        if (problems.isEmpty()) views?.report(advice, projectConfig?.experimentalSyncUi == true)
        val pins = if (configIssue != null || libraryProblem != null || locks.isEmpty()) emptyMap() else try {
            val records = locks.mapValues { (name, file) ->
                val disk = resource(file, MavenLock.LIMIT)
                versions[file] = disk.version
                requireNotNull(disk.bytes) { "无法读取 Maven 锁文件：$name" }
            }
            MavenLock.verify(records, local?.files.orEmpty())
        } catch (bad: IllegalArgumentException) {
            libraryProblem = bad.message ?: "Maven 依赖锁校验失败"
            issue(libraryProblem)
            emptyMap()
        }
        // A configured icon may come from the AAR. Authorize the binaries above, then
        // validate the same merged input names that the phone packager will receive.
        if (local != null && projectConfig != null) {
            try {
                projectConfig.checkFiles({ it in inventory || it in assets }, checkJvmModules, javaFiles.isNotEmpty())
            } catch (invalid: ProjectConfig.Invalid) {
                val at = invalid.locate(assets.getValue("nelua.json").decodeToString())
                configIssue = ConfigIssue(at.line, versions[inventory.getValue("nelua.json")], at.message.take(300), at.start)
                issue(at.message)
            }
        }
        val dependencies = configText?.let {
            DependencyUsage(it, runtimeUses, javaFiles.keys.toSet(), projectTables, versions.toMap(),
                libraries.keys.toSet(), local?.names.orEmpty(), libraryProblem,
                local?.assets?.size ?: 0, local?.resources?.size ?: 0, androidInputs.keys.toSet(),
                local?.links.orEmpty(), pins)
        }
        if (androidInputs.isNotEmpty()) {
            if (!direct) issue("原生 Android 资源仅支持新版 IDE 编译入口")
            else advice.add("已收集 ${androidInputs.size} 份原生 Android 资源")
        }
        if (local != null && projectConfig != null) {
            local.indexWarning?.let { advice.add(it) }
            val profile = projectConfig.runtime
            for (link in local.links) {
                if (advice.size >= 32) break
                val reason = link.warning(profile) ?: continue
                advice.add("${link.owner} 引用 ${link.name}：$reason")
            }
        }
        if (configIssue == null && runtimeUses.isNotEmpty()) RuntimeReferences.report(runtimeUses, projectConfig, advice,
            dependencies?.projectNames.orEmpty())
        if (configIssue == null && (values.isNotEmpty() || refs.isNotEmpty())) {
            try {
                val archive = ResourceArchive.pack(values, assets.keys)
                require(archive.bytes.size <= allowance && assets.size < RunSnapshot.ASSETS) { "资源包超出快照限制" }
                assets["assets/" + ResourceArchive.NAME] = archive.bytes
                for ((key, location) in refs) {
                    try { archive.catalog.validate(key.second, key.first) }
                    catch (invalid: IllegalArgumentException) { issue("$location：${invalid.message}") }
                }
            } catch (invalid: IllegalArgumentException) {
                if (!direct) throw invalid
                val message = invalid.message ?: "资源表无法合并"
                // A diagnostic must never supply a filesystem path. Only previously
                // admitted resource files can become navigation targets.
                val key = projectTables.firstOrNull { message.startsWith("$it：") }
                if (sourceIssue == null && key != null) {
                    val file = inventory.getValue(key)
                    sourceIssue = SourceIssue(file, 0, 1, versions[file], message.take(300))
                }
                issue(message)
            }
        }
        // Carry binary inputs separately from both module text and the merged asset budget.
        if (local != null) assets.putAll(local.files)
        assets.putAll(androidInputs)
        beforeVerify()
        stats?.let { it.inventories++ }
        if (files(root) != inventory || (versions + baselines).any { (file, version) ->
                stats?.let { it.verified++ }
                reader.read(file.path, RunSnapshot.ASSET_BYTES) != version
            }) return Snapshot("工程文件已改变，请重新检查")
        val summary = "${paths.size} 个文件，$count 处模块调用"
        val report = summary + "\n" + if (problems.isEmpty()) "未发现静态依赖问题，已通过前端检查" else problems.joinToString("\n")
        val details = if (advice.isEmpty()) report else report + "\n提示（不影响运行，最多 32 条）\n" + advice.joinToString("\n")
        return if (problems.isEmpty()) Snapshot(details, sources, versions, assets, inputs = inputs, dependencies = dependencies,
            runtime = projectConfig?.runtime ?: RuntimeProfile.LITE)
        else Snapshot(details, configIssue = configIssue, sourceIssue = sourceIssue, inputs = inputs, dependencies = dependencies)
    }
}
