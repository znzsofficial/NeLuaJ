package com.nekolaska.apk

import android.content.Context
import com.nekolaska.compiler.PhoneBuild
import com.nekolaska.config.ProjectBitmap
import com.nekolaska.config.ProjectConfig
import com.nekolaska.layout.ImageAsset
import com.nekolaska.language.RunSnapshot
import com.reandroid.apk.ApkModule
import com.reandroid.archive.ByteInputSource
import com.reandroid.arsc.chunk.TableBlock
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.zip.ZipFile

/** Consumes only the private Android template and the immutable compiler result. */
internal object PhonePack {
    data class Result(val apk: File, val name: String, val identity: ApkIdentity, val hash: String,
                      val certificateSha256: String, val compilation: String = "", val codeSha256: String? = null,
                      val platform: String = "")

    private data class DexEntry(val size: Long, val crc: Long)
    private val dexName = Regex("""classes[^/]*\.dex""")

    // ZIP order need not match the loader's numeric sequence. Reject gaps,
    // duplicate names and non-canonical aliases before assigning the next slot.
    private fun dexLayout(zip: ZipFile): Map<String, DexEntry> {
        val entries = mutableMapOf<String, DexEntry>()
        for (entry in zip.entries().asSequence()) {
            if (!dexName.matches(entry.name)) continue
            require(entry.size > 0 && entries.put(entry.name, DexEntry(entry.size, entry.crc)) == null) {
                "DEX 条目为空或重复：${entry.name}"
            }
        }
        require("classes.dex" in entries && (2..entries.size).all { "classes$it.dex" in entries }) {
            "APK 的 classes.dex 编号不连续"
        }
        return entries
    }

    suspend fun build(context: Context, snapshot: Map<String, ByteArray>,
                      progress: suspend (PackStep) -> Unit = {},
                      beforeBuild: suspend (ProjectConfig) -> Unit = {}): Result {
        val job = currentCoroutineContext()
        val config = ProjectConfig.parse(requireNotNull(snapshot["nelua.json"]) { "缺少 nelua.json" })
        config.checkFiles(snapshot::containsKey)
        config.checkLibraries(snapshot.keys.any(RunSnapshot::library))
        val platform = RuntimeTemplate.Platform(config.minSdk, config.targetSdk, config.orientation)
        val label = config.appName
        val id = config.packageName
        require(id != context.packageName) { "应用包名与 IDE 冲突" }
        val version = config.versionName
        val code = config.versionCode
        val identity = ApkIdentity(id, version, code)
        job.ensureActive()
        beforeBuild(config)
        job.ensureActive()
        val work = BuildWorkspace.create(context)
        try {
            progress(PackStep.TEMPLATE)
            val template = work.resolve("runtime.apk")
            context.assets.open(config.runtime.templateAsset).use { input ->
                template.outputStream().use { output ->
                    val buffer = ByteArray(32 * 1024)
                    var remaining = RuntimeTemplate.MAX_BYTES
                    while (true) {
                        job.ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        remaining -= count
                        require(remaining >= 0) { "Runtime 模板超过 64 MiB" }
                        output.write(buffer, 0, count)
                    }
                }
            }
            val unsigned = work.resolve("unsigned.apk")
            val (resources, originalDex) = ZipFile(template).use {
                RunSnapshot.checkRuntime(it)
                require(it.entries().asSequence().none { e -> e.name.startsWith("lib/") && !e.isDirectory }) {
                    "Runtime 模板已有原生库，无法安全合并 ABI"
                }
                RuntimeTemplate.resources(it) to dexLayout(it)
            }
            job.ensureActive()
            ZipFile(context.applicationInfo.sourceDir).use(RunSnapshot::checkRuntime)
            job.ensureActive()
            progress(PackStep.COMPILE)
            data class Built(val image: PhoneBuild.Image, val iconPath: String, val theme: Int,
                             val linked: AndroidResources.Linked, val icon: ByteArray?, val addedDex: Pair<String, ByteArray>?)
            val (image, iconPath, theme, linked, icon, addedDex) = BuildWorkspace.mutex.withLock {
                job.ensureActive()
                ApkModule.loadApkFile(template).use { apk ->
                    apk.apkSignatureBlock = null
                    // Preserve the VM service provider and license files.
                    apk.removeInputSource("META-INF/MANIFEST.MF")
                    apk.removeDir("assets")
                    val iconPath = RuntimeTemplate.iconPath(apk.androidManifest, apk.tableBlock)
                    require(iconPath in resources) { "模板应用图标不存在" }
                    // Use the exact table that will be signed. A second ID allocation can invalidate R constants.
                    lateinit var linked: AndroidResources.Linked
                    val image = try {
                        PhoneBuild.compileExport(context.noBackupFilesDir, snapshot, config.selection,
                            config.trustedJava, { !job.isActive }, id) { files ->
                            linked = AndroidResources.link(apk, files, resources.keys) { job.ensureActive() }
                            PhoneBuild.Symbols(linked.symbols, linked.styleables, null)
                        }
                    } catch (e: Exception) {
                        job.ensureActive()
                        throw e
                    }
                    val assets = image.assets()
                    val addedDex = image.dex()?.let { "classes${originalDex.size + 1}.dex" to it }
                    job.ensureActive()
                    progress(PackStep.MERGE)
                    val icon = config.icon?.let { path ->
                        val bytes = requireNotNull(assets[path]) { "图标不存在 $path" }
                        val decoded = ProjectBitmap.decode(bytes, ImageAsset.MAX_PIXELS)
                        decoded.bitmap.recycle()
                        require(decoded.canBeIcon()) { "图标须为不超过 2048 × 2048 的 PNG" }
                        bytes
                    }
                    val theme = RuntimeTemplate.configure(apk.androidManifest, platform, config.permissions,
                        image.android().manifest())
                    if (image.android().nativeLibraries().isNotEmpty())
                        RuntimeTemplate.extractNativeLibraries(apk.androidManifest)
                    apk.packageName = id
                    apk.androidManifest.apply {
                        setApplicationLabel(label)
                        setVersionName(version)
                        setVersionCode(code.toInt())
                        setDebuggable(false)
                    }
                    apk.refreshManifest()
                    apk.refreshTable()
                    if (icon != null) {
                        requireNotNull(apk.removeInputSource(iconPath)) { "模板未包含 $iconPath" }
                        apk.add(ByteInputSource(icon, iconPath))
                    }
                    for ((key, bytes) in assets) {
                        job.ensureActive()
                        require(key.startsWith("assets/") && key.split('/').none { it in setOf(".", "..", "") })
                        apk.add(ByteInputSource(bytes, key))
                    }
                    addedDex?.let { (key, bytes) -> apk.add(ByteInputSource(bytes, key)) }
                    for ((key, bytes) in image.android().nativeLibraries()) {
                        job.ensureActive()
                        apk.add(ByteInputSource(bytes, key))
                    }
                    job.ensureActive()
                    apk.writeApk(unsigned)
                    Built(image, iconPath, theme, linked, icon, addedDex)
                }
            }
            job.ensureActive()
            progress(PackStep.SIGN)
            val assets = image.assets()
            val signed = work.resolve("result.apk")
            val keys = context.filesDir.resolve("nelua-test-key").apply { mkdirs() }
            val signer = MySigner(keys, context.getSharedPreferences("nelua-test-key", Context.MODE_PRIVATE))
            val cert = signer.certificateSha256()
            job.ensureActive()
            signer.sign(unsigned, signed, cert)
            job.ensureActive()
            progress(PackStep.VERIFY)
            verifyHandoffApk(signed, identity, cert)
            val manifest = readBuildManifest(signed)
            require(!manifest.isDebuggable) { "导出应用仍允许调试，已停止交付" }
            require(manifest.applicationLabelString == label) { "应用名校验失败" }
            require(RuntimeTemplate.checkPlatform(manifest, platform, config.permissions,
                image.android().manifest()) == theme) {
                "签名后应用主题引用不一致"
            }
            ZipFile(signed).use { zip ->
                RunSnapshot.checkRuntime(zip)
                val actual = RuntimeTemplate.resources(zip)
                require(actual.size == resources.size + linked.files.size && iconPath in actual &&
                    linked.files.all { (key, value) -> actual[key] == value } && resources.all { (key, value) ->
                    (key == iconPath && icon != null) || actual[key] == value
                }) { "签名后 APK 资源与模板不一致" }
                BuildWorkspace.mutex.withLock {
                    job.ensureActive()
                    zip.getInputStream(zip.getEntry("resources.arsc")).use {
                        val table = TableBlock.load(it)
                        linked.verify(table)
                        require(RuntimeTemplate.iconPath(manifest, table) == iconPath) {
                            "签名后应用图标绑定不一致"
                        }
                    }
                }
                requireNotNull(zip.getEntry("META-INF/services/org.luajvm.spi.CoroutineThreads")) {
                    "Runtime 缺少 Android 协程服务"
                }
                val buffer = ByteArray(16 * 1024)
                fun verify(key: String, bytes: ByteArray) {
                    job.ensureActive()
                    val entry = requireNotNull(zip.getEntry(key)) { "APK 缺少 $key" }
                    require(entry.size == bytes.size.toLong()) { "APK 条目大小不符 $key" }
                    zip.getInputStream(entry).use { input ->
                        var offset = 0
                        while (offset < bytes.size) {
                            job.ensureActive()
                            val count = input.read(buffer, 0, minOf(buffer.size, bytes.size - offset))
                            require(count > 0 && (0 until count).all { buffer[it] == bytes[offset + it] }) {
                                "APK 条目校验失败 $key"
                            }
                            offset += count
                        }
                        require(input.read() == -1) { "APK 条目长度异常 $key" }
                    }
                }
                val layout = dexLayout(zip)
                if (addedDex == null) {
                    require(layout == originalDex) { "签名后 Runtime DEX 与模板不一致" }
                } else {
                    val (key, bytes) = addedDex
                    require(key in layout && layout - key == originalDex) { "签名后 Runtime DEX 与模板不一致" }
                    verify(key, bytes)
                }
                for ((key, bytes) in assets) verify(key, bytes)
                val natives = image.android().nativeLibraries()
                RuntimeTemplate.checkNativeLibraries(manifest, zip, natives.keys)
                for ((key, bytes) in natives) verify(key, bytes)
                if (icon != null) verify(iconPath, icon)
            }
            progress(PackStep.PUBLISH)
            return publish(context, signed, label, identity, cert)
                .copy(compilation = image.report(), codeSha256 = image.codeSha256(),
                    platform = listOf(platformSummary(config), image.resourceSummary()).filter { it.isNotEmpty() }.joinToString("\n"))
        } finally {
            BuildWorkspace.release(work)
        }
    }

    /** Re-sign a private copy of the confirmed bytes. Never reopen a possibly revoked IDE URI. */
    suspend fun resign(context: Context, previous: Result, signing: PhoneSigning): Result {
        val job = currentCoroutineContext()
        job.ensureActive()
        val work = BuildWorkspace.create(context)
        try {
            val input = work.resolve("previous.apk")
            previous.apk.copyTo(input)
            require(sha256(input) { job.ensureActive() } == previous.hash) { "原 APK 已改变，请重新打包" }
            verifyHandoffApk(input, previous.identity, previous.certificateSha256)
            job.ensureActive()
            val signed = work.resolve("result.apk")
            signing.sign(input, signed)
            job.ensureActive()
            verifyHandoffApk(signed, previous.identity, signing.certificateSha256)
            require(manifestBytesEqual(input, signed)) { "重新签名后应用清单已改变" }
            return publish(context, signed, previous.name, previous.identity, signing.certificateSha256, previous.apk)
                .copy(compilation = previous.compilation, codeSha256 = previous.codeSha256, platform = previous.platform)
        } finally {
            BuildWorkspace.release(work)
        }
    }

    private suspend fun publish(context: Context, signed: File, label: String, identity: ApkIdentity,
                                cert: String, previous: File? = null): Result {
        val job = currentCoroutineContext()
        val hash = sha256(signed) { job.ensureActive() }
        val dir = context.cacheDir.resolve("nelua-outputs").apply { mkdirs() }
        val expire = System.currentTimeMillis() - 24 * 3600000L
        dir.listFiles()?.filter { it != previous && it.extension == "apk" && it.lastModified() < expire }
            ?.forEach { it.delete() }
        job.ensureActive()
        val out = File.createTempFile("${identity.packageName}-${identity.versionCode}-", ".apk", dir)
        try {
            check(signed.renameTo(out)) { "无法保存已验证的 APK" }
            job.ensureActive()
            return Result(out, label, identity, hash, cert)
        } catch (e: Exception) {
            out.delete()
            throw e
        }
    }
}
