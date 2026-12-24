package com.nekolaska.home

import com.nekolaska.config.ProjectLibraries
import com.nekolaska.editor.MavenLock
import java.util.concurrent.CancellationException

/** Explicit import only. The caller owns the repository, transport, preview and atomic publication. */
internal class MavenResolver(
    private val fetch: (path: String, maxBytes: Int) -> ByteArray,
    private val cancelled: () -> Boolean = { false }
) {
    data class Artifact(val coordinate: String, val path: String, val sha256: String, val repositoryPath: String)
    class Plan(val files: Map<String, ByteArray>, val artifacts: List<Artifact>)

    companion object {
        private val group = Regex("[A-Za-z0-9_][A-Za-z0-9_-]*(?:\\.[A-Za-z0-9_][A-Za-z0-9_-]*)*")
        private val segment = Regex("[A-Za-z0-9_][A-Za-z0-9_.-]*")
        private val property = Regex("\\$\\{([a-zA-Z0-9_.-]+)\\}")
        private fun parse(text: String): Id {
            require(text.length <= 256) { "Maven 坐标过长" }
            val parts = text.trim().split(':')
            require(parts.size == 3) { "坐标应为 groupId:artifactId:version" }
            return Id(parts[0], parts[1], parts[2])
        }
        fun coordinate(text: String) = parse(text).toString()
    }

    private data class Id(val g: String, val a: String, val v: String) {
        init {
            require(g.length in 1..128 && group.matches(g) && a.length + v.length <= 119 &&
                segment.matches(a) && segment.matches(v) && ".." !in a && ".." !in v &&
                !a.endsWith('.') && !v.endsWith('.') && !v.endsWith("SNAPSHOT", true) &&
                !v.equals("LATEST", true) && !v.equals("RELEASE", true)) {
                "需要固定版本的 Maven 坐标：${toString().take(240)}"
            }
        }
        val ga get() = "$g:$a"
        val base get() = "${g.replace('.', '/')}/$a/$v/$a-$v"
        override fun toString() = "$g:$a:$v"
    }
    private data class Dependency(val id: Id, val type: String?, val excluded: Set<String>)
    private data class Declaration(val version: String?, val type: String?, val scope: String?,
                                   val optional: Boolean?, val classifier: String?, val excluded: Set<String>)
    private data class Model(val packaging: String, val properties: Map<String, String>,
                             val managed: Map<String, Declaration>, val dependencies: Map<String, Declaration>)
    private data class Visit(val id: Id, val excludes: Set<String>)

    fun resolve(coordinates: List<String>): Plan {
        require(coordinates.size in 1..ProjectLibraries.MAX_FILES) { "请填写 1 至 16 个坐标" }
        val roots = coordinates.map(::parse).distinct()
        val session = Session()
        roots.forEach { session.walk(Dependency(it, null, emptySet()), emptySet()) }
        return session.download()
    }

    private fun active() {
        if (cancelled() || Thread.currentThread().isInterrupted) throw CancellationException()
    }
    private fun read(path: String, limit: Int): ByteArray {
        active()
        require(limit > 0) { "下载超过总量限制" }
        val bytes = fetch(path, limit)
        active()
        require(bytes.size in 1..limit) { "$path 为空或超过上限" }
        return bytes
    }

    private inner class Session {
        private var metadata = 2 * 1024 * 1024
        private var expansionBudget = 32_768
        private val models = mutableMapOf<Id, Model>()
        private val loading = linkedSetOf<Id>()
        private val versions = mutableMapOf<String, Id>()
        private val stack = linkedSetOf<Id>()
        private val visited = mutableSetOf<Visit>()
        private var edges = 4096
        private val artifacts = linkedMapOf<Id, String>()

        private fun model(id: Id): Model {
            active()
            models[id]?.let { return it }
            require(loading.size < 12 && models.size + loading.size < 32) { "POM 超过 32 个或继承链过深" }
            require(loading.add(id)) { "父 POM 或 BOM 循环：$id" }
            val bytes = read("${id.base}.pom", minOf(256 * 1024, metadata))
            metadata -= bytes.size
            val xml = MavenPom.parse(bytes)
            val parentId = xml["parent"]?.let {
                Id(it["groupId"]?.text.orEmpty(), it["artifactId"]?.text.orEmpty(), it["version"]?.text.orEmpty())
            }
            val parent = parentId?.let(::model)
            val props = parent?.properties.orEmpty() + xml["properties"]?.properties().orEmpty()
            require(props.size <= 1024) { "继承的 POM 属性过多" }
            val env = props + mapOf(
                "project.groupId" to id.g, "project.artifactId" to id.a, "project.version" to id.v,
                "pom.groupId" to id.g, "pom.artifactId" to id.a, "pom.version" to id.v,
                "project.parent.version" to parentId?.v.orEmpty(), "project.parent.groupId" to parentId?.g.orEmpty()
            )
            fun expand(raw: String): String {
                var value = raw
                repeat(12) {
                    require(value.length <= 512) { "POM 属性值过长" }
                    if ('$' !in value) return value
                    value = property.replace(value) { match ->
                        val key = match.groupValues[1]
                        val replacement = env[key]
                        require(--expansionBudget >= 0 && replacement != null && replacement.length <= 512) {
                            "无法解析 POM 属性 $key"
                        }
                        replacement
                    }
                }
                error("POM 属性循环或过深：$id")
            }
            fun MavenPom.field(key: String) = this[key]?.text?.let(::expand)
            require((xml.field("groupId") ?: parentId?.g) == id.g && xml.field("artifactId") == id.a &&
                (xml.field("version") ?: parentId?.v) == id.v) { "POM 与请求坐标 $id 不符" }
            val packaging = when (val pkg = xml.field("packaging") ?: "jar") {
                "bundle" -> "jar"
                "jar", "aar", "pom" -> pkg
                else -> error("不支持 Maven 打包类型 $pkg")
            }
            val managed = parent?.managed.orEmpty().toMutableMap()
            val dependencies = parent?.dependencies.orEmpty().toMutableMap()
            fun collect(container: MavenPom?, management: Boolean) {
                val local = mutableSetOf<String>()
                for (node in container?.all("dependency").orEmpty()) {
                    // Classifiers identify separate artifacts. A managed test/sources entry
                    // cannot supply a version for the main binary. Explicit requests for
                    // classified runtime dependencies are still rejected by walk().
                    if (management && node["classifier"] != null) continue
                    val scope = node.field("scope")
                    val optional = node.field("optional")?.let {
                        requireNotNull(it.toBooleanStrictOrNull()) { "POM optional 值无效" }
                    }
                    val g = node.field("groupId").orEmpty()
                    val a = node.field("artifactId").orEmpty()
                    val key = "$g:$a"
                    if (!management && (scope in listOf("test", "provided", "system") || optional == true)) {
                        val inherited = dependencies[key]
                        if (inherited != null && inherited.classifier == null && node["classifier"] == null &&
                            (inherited.type ?: "jar") == (node.field("type") ?: "jar")) dependencies.remove(key)
                        continue
                    }
                    if (scope == "import") {
                        require(management && node.field("type") == "pom") { "只支持 BOM 导入" }
                        val bom = model(Id(g, a, node.field("version").orEmpty()))
                        require(bom.packaging == "pom") { "$key 不是 BOM" }
                        bom.managed.forEach { (name, entry) -> managed.putIfAbsent(name, entry) }
                    } else {
                        require(local.add(key)) { "重复 Maven 依赖：$key" }
                        val excluded = mutableSetOf<String>()
                        for (item in node["exclusions"]?.all("exclusion").orEmpty()) {
                            val groupId = item.field("groupId") ?: error("无效排除")
                            val artifact = item.field("artifactId") ?: error("无效排除")
                            require((groupId == "*" || group.matches(groupId)) &&
                                (artifact == "*" || segment.matches(artifact))) { "无效排除：$groupId:$artifact" }
                            excluded.add("$groupId:$artifact")
                        }
                        val declaration = Declaration(node.field("version"), node.field("type"), scope,
                            optional, node.field("classifier"), excluded)
                        (if (management) managed else dependencies)[key] = declaration
                    }
                }
            }
            collect(xml["dependencyManagement"]?.get("dependencies"), true)
            collect(xml["dependencies"], false)
            require(managed.size + dependencies.size <= 1024) { "POM 依赖声明过多" }
            val result = Model(packaging, props, managed, dependencies)
            loading.remove(id)
            models[id] = result
            return result
        }

        fun walk(edge: Dependency, exclusions: Set<String>) {
            val id = edge.id
            active()
            val selected = versions.getOrPut(id.ga) { id }
            require(selected == id) { "Maven 版本冲突：$selected 与 $id，请统一依赖版本" }
            require(stack.add(id)) { "Maven 依赖循环：$id" }
            val model = model(id)
            require(edge.type == null || edge.type == model.packaging) { "$id 的制品类型与 POM 不一致" }
            val blocked = exclusions + edge.excluded
            require(blocked.size <= 256 && visited.size < 256) { "Maven 排除路径过多" }
            if (visited.add(Visit(id, blocked))) {
                if (model.packaging != "pom") {
                    artifacts[id] = model.packaging
                    require(artifacts.size <= ProjectLibraries.MAX_FILES) { "传递依赖超过 16 个制品" }
                }
                for ((key, node) in model.dependencies) {
                    require(--edges >= 0) { "Maven 依赖图过大" }
                    val g = key.substringBefore(':')
                    val a = key.substringAfter(':')
                    if (key in blocked || "$g:*" in blocked || "*:$a" in blocked || "*:*" in blocked) continue
                    val managed = model.managed[key]
                    val scope = node.scope ?: managed?.scope ?: "compile"
                    if (scope in listOf("test", "provided", "system") || (node.optional ?: managed?.optional) == true) continue
                    require(scope == "compile" || scope == "runtime") { "不支持 Maven 范围 $scope" }
                    require(node.classifier == null && managed?.classifier == null) { "不支持附加制品 $key" }
                    val version = node.version ?: managed?.version ?: error("缺少版本：$key")
                    val next = Id(g, a, version.removeSurrounding("[", "]"))
                    val skip = node.excluded + managed?.excluded.orEmpty()
                    walk(Dependency(next, node.type ?: managed?.type, skip), blocked)
                }
            }
            stack.remove(id)
        }

        fun download(): Plan {
            require(artifacts.isNotEmpty()) { "没有可导入的 JAR 或 AAR" }
            var remaining = ProjectLibraries.MAX_TOTAL
            val files = linkedMapOf<String, ByteArray>()
            val seen = mutableSetOf<String>()
            val details = artifacts.map { (id, extension) ->
                val path = "libs/${id.a}-${id.v}.$extension"
                require(ProjectLibraries.path(path) && seen.add(path.lowercase())) { "制品文件名冲突：$path" }
                val remote = "${id.base}.$extension"
                val bytes = read(remote, minOf(ProjectLibraries.MAX_FILE, remaining))
                remaining -= bytes.size
                files[path] = bytes
                Artifact(id.toString(), path, MavenLock.hash(bytes), remote)
            }
            ProjectLibraries.read(files) { cancelled() || Thread.currentThread().isInterrupted }
            active()
            return Plan(files, details)
        }
    }
}
