package com.nekolaska.apk

import com.nekolaska.config.AarManifest
import com.nekolaska.config.ProjectConfig
import com.reandroid.arsc.chunk.TableBlock
import com.reandroid.arsc.chunk.xml.AndroidManifestBlock
import com.reandroid.arsc.value.ValueType
import java.util.zip.ZipFile

/** Private build-time templates only. Never infer resource identity from ZIP order or filenames. */
internal object RuntimeTemplate {
    // Let PackageManager select and extract the ABI. Installing the APK does not
    // depend on the ZIP writer or signer preserving 16 KiB entry offsets.
    fun extractNativeLibraries(manifest: AndroidManifestBlock) {
        manifest.applicationElement.getOrCreateAndroidAttribute("extractNativeLibs", android.R.attr.extractNativeLibs)
            .setValueAsBoolean(true)
    }

    fun checkNativeLibraries(manifest: AndroidManifestBlock, apk: ZipFile, expected: Set<String>) {
        val remaining = expected.toMutableSet()
        for (entry in apk.entries().asSequence()) {
            if (!entry.name.startsWith("lib/") || entry.isDirectory) continue
            require(remaining.remove(entry.name)) { "签名后 APK 原生库重复或未声明：${entry.name}" }
        }
        require(remaining.isEmpty()) { "签名后 APK 缺少原生库：${remaining.first()}" }
        if (expected.isNotEmpty()) {
            val extract = manifest.applicationElement.searchAttributeByResourceId(android.R.attr.extractNativeLibs)
            require(extract?.valueType == ValueType.BOOLEAN && extract.valueAsBoolean) {
                "签名后 APK 未启用安装时提取原生库"
            }
        }
    }

    const val MAX_BYTES = 64L * 1024 * 1024
    private const val LAUNCHER = "com.nekolaska.ui.LuaScreenActivity"
    private const val PAGE = "com.nekolaska.ui.ProjectPageActivity"
    private const val INTERNET = "android.permission.INTERNET"
    private val componentTags = setOf("activity", "service", "receiver")

    /** Read from the frozen config, never the Android version of the phone doing the build. */
    data class Platform(val minSdk: Int, val targetSdk: Int, val orientation: String) {
        val direction = when (orientation) {
            "system" -> null
            "landscape" -> 0
            "portrait" -> 1
            else -> throw IllegalArgumentException("未知屏幕方向")
        }

        init {
            require(targetSdk in ProjectConfig.DEFAULT_TARGET_SDK..ProjectConfig.MAX_TARGET_SDK &&
                minSdk in ProjectConfig.MIN_SDK..targetSdk) { "工程 SDK 超出 Runtime 支持范围" }
        }
    }

    private fun activities(manifest: AndroidManifestBlock) = listOf(LAUNCHER, PAGE).map { name ->
        val activity = requireNotNull(manifest.getActivity(name, false)) { "Runtime 缺少 $name" }
        val exported = activity.searchAttributeByResourceId(android.R.attr.exported)
        val launcher = name == LAUNCHER
        require(exported?.valueType == ValueType.BOOLEAN && exported.valueAsBoolean == launcher &&
            activity.searchAttributeByResourceId(android.R.attr.enabled) == null &&
            activity.elementsCount == (if (launcher) 1 else 0)) {
            "Runtime 页面导出策略不符：$name"
        }
        if (launcher) {
            val filter = requireNotNull(activity.getElement("intent-filter"))
            require(filter.elementsCount == 2 && filter.getElementsCount("action") == 1 &&
                filter.getElementsCount("category") == 1 &&
                filter.getElement("action").searchAttributeByResourceId(android.R.attr.name)?.valueAsString ==
                    "android.intent.action.MAIN" &&
                filter.getElement("category").searchAttributeByResourceId(android.R.attr.name)?.valueAsString ==
                    "android.intent.category.LAUNCHER") { "Runtime 启动入口过滤器不符" }
        }
        activity
    }

    private fun approved(platform: Platform, permissions: Set<String>, libraries: AarManifest?): List<AarManifest.Component> {
        if (libraries == null) return emptyList()
        // An AAR is a requirement, not authorization to change minSdk or grant additional permissions.
        libraries.check(platform.minSdk, permissions)
        val classes = mutableSetOf(LAUNCHER, PAGE)
        return libraries.components().onEach {
            require(it.tag() in componentTags && classes.add(it.name())) {
                "依赖组件无效或与已有组件重复：${it.name()}"
            }
        }.sortedWith(compareBy({ it.tag() }, { it.name() }))
    }

    fun configure(manifest: AndroidManifestBlock, platform: Platform, permissions: Set<String>,
                  libraryManifest: AarManifest? = null): Int {
        val components = approved(platform, permissions, libraryManifest)
        val theme = checkPlatform(manifest, Platform(ProjectConfig.MIN_SDK, ProjectConfig.DEFAULT_TARGET_SDK, "system"),
            emptySet())
        manifest.setMinSdkVersion(platform.minSdk)
        manifest.setTargetSdkVersion(platform.targetSdk)
        platform.direction?.let { value ->
            for (activity in activities(manifest)) {
                activity.getOrCreateAndroidAttribute("screenOrientation", android.R.attr.screenOrientation).apply {
                    valueType = ValueType.DEC
                    data = value
                }
            }
        }
        for (permission in (permissions - INTERNET).sorted()) manifest.addUsesPermission(permission)
        for (component in components) {
            val element = manifest.applicationElement.newElement(component.tag())
            element.createAndroidAttribute("name", android.R.attr.name).setValueAsString(component.name())
            element.createAndroidAttribute("exported", android.R.attr.exported).setValueAsBoolean(false)
        }
        return theme
    }

    fun checkPlatform(manifest: AndroidManifestBlock, platform: Platform, permissions: Set<String>,
                      libraryManifest: AarManifest? = null): Int {
        checkManifest(manifest, permissions)
        val expected = approved(platform, permissions, libraryManifest).associate { it.name() to it.tag() }.toMutableMap()
        val app = requireNotNull(manifest.applicationElement)
        val sdk = requireNotNull(manifest.manifestElement.getElement("uses-sdk")) { "Runtime 缺少 uses-sdk" }
        require(manifest.manifestElement.getElementsCount("uses-sdk") == 1 &&
            sdk.attributeCount == 2 && sdk.elementsCount == 0 &&
            manifest.minSdkVersion == platform.minSdk && manifest.targetSdkVersion == platform.targetSdk) {
            "Runtime 最低或目标 SDK 不匹配"
        }
        require(app.elementsCount == expected.size + 2 && app.getElementsCount("activity-alias") == 0 &&
            manifest.mainActivityClassName == LAUNCHER) { "Runtime 页面入口不匹配" }
        for (tag in componentTags) for (entry in manifest.listApplicationElementsByTag(tag)) {
            val name = entry.searchAttributeByResourceId(android.R.attr.name)
            require(name?.valueType == ValueType.STRING) { "Runtime 组件类名无效" }
            val type = name.valueAsString
            if (tag == "activity" && (type == LAUNCHER || type == PAGE)) continue
            val exported = entry.searchAttributeByResourceId(android.R.attr.exported)
            require(expected.remove(type) == tag && entry.attributeCount == 2 && entry.elementsCount == 0 &&
                exported?.valueType == ValueType.BOOLEAN && !exported.valueAsBoolean) {
                "依赖组件与已确认的非导出声明不一致：$type"
            }
        }
        require(expected.isEmpty()) { "缺少依赖组件：${expected.keys.first()}" }
        for (activity in activities(manifest)) {
            val direction = activity.searchAttributeByResourceId(android.R.attr.screenOrientation)
            require(if (platform.direction == null) direction == null else
                direction?.valueType == ValueType.DEC && direction.data == platform.direction) {
                "Runtime 页面方向与配置不一致"
            }
        }
        val theme = requireNotNull(app.searchAttributeByResourceId(android.R.attr.theme)) { "Runtime 缺少主题" }
        require(theme.valueType == ValueType.REFERENCE && theme.data != 0) { "Runtime 主题引用无效" }
        return theme.data
    }

    // The shell merger removes Startup and AndroidX's private dynamic receiver permission.
    // Fail closed if a dependency reintroduces either. Renaming the package would leave
    // template authorities and signature permissions shared between unrelated projects.
    fun checkManifest(manifest: AndroidManifestBlock, extra: Set<String> = emptySet()) {
        val root = requireNotNull(manifest.manifestElement)
        val app = requireNotNull(manifest.applicationElement)
        require(root.getElementsCount("application") == 1 &&
            app.searchAttributeByResourceId(android.R.attr.enabled) == null) { "Runtime 应用声明异常" }
        require(app.getElementsCount("provider") == 0) { "Runtime 模板不允许残留 Provider" }
        for (tag in listOf("permission", "permission-group", "permission-tree",
            "uses-permission-sdk-23", "uses-permission-sdk-m")) {
            require(root.getElementsCount(tag) == 0) { "Runtime 模板不允许残留 $tag" }
        }
        val allowed = extra + INTERNET
        require(manifest.usesPermissions.toSet() == allowed && root.getElementsCount("uses-permission") == allowed.size) {
            "应用权限与工程声明不一致"
        }
        for (permission in allowed) {
            val element = requireNotNull(manifest.getUsesPermission(permission))
            require(element.attributeCount == 1 && element.elementsCount == 0) {
                "应用权限声明存在额外限制或属性：$permission"
            }
        }
    }

    fun iconPath(manifest: AndroidManifestBlock, table: TableBlock): String {
        val id = manifest.iconResourceId
        val round = manifest.roundIconResourceId
        require(id != 0 && (round == 0 || round == id)) { "模板图标引用无效或包含独立的圆形图标" }
        val resource = requireNotNull(table.getResource(id)) { "模板资源表缺少应用图标" }
        require(resource.packageName == manifest.packageName) { "模板图标所属包与应用不一致" }
        return iconEntry(resource.asSequence().map {
            require(it.valueType == ValueType.STRING) { "模板图标须直接引用 PNG" }
            it.valueAsString
        })
    }

    fun iconEntry(paths: Sequence<String>): String {
        val path = requireNotNull(paths.distinct().singleOrNull()) { "模板图标必须绑定唯一 PNG 路径" }
        require(path.startsWith("res/") && path.endsWith(".png") && '\\' !in path &&
            path.split('/').none { it == "." || it == ".." || it.isEmpty() }) { "模板图标路径无效" }
        return path
    }

    fun resources(zip: ZipFile): Map<String, AndroidResources.FileInfo> {
        require(zip.size() <= 16384) { "Runtime 资源条目过多" }
        require((zip.getEntry("resources.arsc")?.size ?: 0L) in 1L..16L * 1024 * 1024) {
            "Runtime 资源表缺失或超过 16 MiB"
        }
        val files = mutableMapOf<String, AndroidResources.FileInfo>()
        for (entry in zip.entries().asSequence()) {
            if (!entry.name.startsWith("res/") || entry.isDirectory) continue
            require(files.put(entry.name, AndroidResources.FileInfo(entry.size, entry.crc)) == null) {
                "Runtime 资源路径重复：" + entry.name
            }
        }
        return files
    }
}
