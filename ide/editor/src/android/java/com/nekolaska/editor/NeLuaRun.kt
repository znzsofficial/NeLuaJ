package com.nekolaska.editor

import androidx.activity.ComponentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import android.content.Intent
import android.content.ComponentName
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ResultReceiver
import android.os.Parcel
import androidx.core.content.FileProvider
import com.nekolaska.language.NeLuaSource
import com.nekolaska.language.RunDiagnostic
import com.nekolaska.language.RunSnapshot
import com.nekolaska.layout.RuntimeProfile
import github.znzsofficial.neluaj.BuildConfig
import java.io.File
import java.lang.ref.WeakReference
import java.util.function.Consumer

/** Native jobs stay inside the IDE. Only legacy companions need a signature and a URI grant. */
object NeLuaRun {
    private const val LEGACY_BUILDER = "com.nekolaska.Builder"
    private const val RUNNER = "com.nekolaska.nelua.runner"

    @JvmStatic fun embedded(): Boolean = BuildConfig.NELUA_EMBEDDED

    internal fun target(ide: String, pack: Boolean, internalRunner: Boolean): String = when {
        ide == RunSnapshot.NATIVE_IDE -> ide
        pack -> LEGACY_BUILDER
        internalRunner -> ide
        else -> RUNNER
    }

    // A v2 companion can still accept the original IDE's lowered snapshots.
    // Sending raw source to a v1 endpoint would silently change the compiler.
    internal fun compatible(contract: String, advertised: String?, nativeInput: Boolean): Boolean =
        when (contract) {
            RunSnapshot.DIRECT_CONTRACT -> advertised == RunSnapshot.DIRECT_CONTRACT && nativeInput
            RunSnapshot.CONTRACT -> advertised == RunSnapshot.CONTRACT || advertised == RunSnapshot.DIRECT_CONTRACT
            else -> false
        }

    class Plan internal constructor(
        val error: String?, internal val file: File?, private val root: File,
        private val lines: Map<String, Int>, private val versions: Map<File, String>,
        val configLocation: Location? = null,
        internal val storageScope: String? = null,
        val sourceLocation: Location? = null,
        internal val contract: String = RunSnapshot.CONTRACT,
        private val drafts: Map<File, List<Byte>> = emptyMap(),
        internal val configBytes: ByteArray? = null,
        internal val containsJava: Boolean = false,
        internal val libraries: Map<String, String> = emptyMap(),
        internal val runtime: RuntimeProfile = RuntimeProfile.LITE
    ) {
        fun discard() { file?.delete() }
        fun locate(message: String): Location? = resolve(RunDiagnostic.from(message))
        internal fun locateDiagnostic(error: RunDiagnostic, revision: Long, current: Long): Location? =
            if (revision == current) locateSource(error) else null

        internal fun locateSource(error: RunDiagnostic): Location? = resolve(error.forSources(lines))

        private fun resolve(error: RunDiagnostic): Location? {
            val relative = error.module() ?: return null
            val last = lines[relative] ?: return null
            val line = error.line().takeIf { it in 1..last } ?: return null
            val target = root.resolve(relative)
            return Location(target.path, line, versions[target], draft = drafts[target], column = error.column())
        }
    }
    data class Location(val path: String, val line: Int, val version: String?, val offset: Int? = null,
                        val draft: List<Byte>? = null, val column: Int = 0) {
        internal fun withDraft(overlays: Map<File, String>): Location {
            val text = overlays[File(path)] ?: return this
            return copy(version = null, draft = fingerprint(text))
        }
    }

    internal fun fingerprint(text: String): List<Byte> =
        java.security.MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).toList()

    /** Worker only. Never send disk paths or a saved substitute for the current editor text. */
    @JvmStatic fun prepare(cache: String, rootPath: String, current: String, buffer: String): Plan =
        prepare(cache, rootPath, current, buffer, direct = false)

    internal fun prepareDirect(cache: String, rootPath: String, current: String, buffer: String,
                               pack: Boolean = false, overlays: Map<File, String> = emptyMap(),
                               storageScope: java.util.UUID? = null): Plan =
        prepare(cache, rootPath, current, buffer, direct = true, pack = pack, overlays = overlays,
            storageScope = storageScope)

    private fun prepare(cache: String, rootPath: String, current: String, buffer: String,
                        direct: Boolean, pack: Boolean = false, overlays: Map<File, String> = emptyMap(),
                        storageScope: java.util.UUID? = null): Plan {
        val root = File(rootPath)
        fun failed(reason: String) = Plan(reason, null, root, emptyMap(), emptyMap())
        return try {
            val snapshot = NeLuaProject.snapshot(root, File(current), buffer, direct = direct,
                checkJvmModules = direct || pack, overlays = overlays)
            snapshot.configIssue?.let {
                return Plan(it.message, null, root, emptyMap(), emptyMap(),
                    Location(root.resolve("nelua.json").path, it.line, it.version, it.offset).withDraft(snapshot.inputs))
            }
            snapshot.sourceIssue?.let {
                return Plan(snapshot.report, null, root, emptyMap(), emptyMap(),
                    sourceLocation = Location(it.file.path, it.line, it.version, it.offset).withDraft(snapshot.inputs))
            }
            if (snapshot.sources.isEmpty()) return failed(snapshot.report)
            val dir = File(cache, "nelua-runs")
            dir.mkdirs()
            val expiry = System.currentTimeMillis() - 24 * 3600000L
            dir.listFiles()?.filter { it.name.endsWith(".nlr") && it.lastModified() < expiry }?.forEach { it.delete() }
            val temp = File.createTempFile("run-", ".nlr", dir)
            try {
                temp.outputStream().buffered().use { RunSnapshot.write(it, snapshot.sources, snapshot.assets) }
                val scope = (storageScope ?: java.util.UUID.nameUUIDFromBytes(root.canonicalPath.toByteArray())).toString()
                val lines = snapshot.sources.mapValues { (_, source) -> NeLuaSource.line(source, source.length) }
                Plan(null, temp, root, lines, snapshot.versions, storageScope = scope,
                    contract = if (direct) RunSnapshot.DIRECT_CONTRACT else RunSnapshot.CONTRACT,
                    configBytes = snapshot.assets["nelua.json"],
                    runtime = snapshot.runtime,
                    containsJava = snapshot.sources.keys.any(RunSnapshot::javaSource),
                    libraries = snapshot.assets.keys.filter(RunSnapshot::library).associateWith {
                        snapshot.versions.getValue(root.resolve(it))
                    },
                    drafts = snapshot.inputs.filterKeys { it.extension == "lua" || it.extension == "java" }
                        .mapValues { fingerprint(it.value) })
            } catch (error: Exception) {
                temp.delete()
                throw error
            }
        } catch (error: Exception) {
            failed(error.message?.take(300) ?: "NeLua snapshot unavailable")
        } catch (_: StackOverflowError) { failed("NeLua nesting limit") }
    }

    // Bundle writes a Parcelable's concrete class name. The separate Runner only has
    // the framework class, so pass its Binder-backed proxy, never our IDE subclass.
    private fun remote(receiver: ResultReceiver): ResultReceiver {
        val parcel = Parcel.obtain()
        return try {
            receiver.writeToParcel(parcel, 0)
            parcel.setDataPosition(0)
            ResultReceiver.CREATOR.createFromParcel(parcel)
        } finally { parcel.recycle() }
    }

    /** Owned by an editor session, never by a Binder or a particular Activity. */
    internal interface RunEvents {
        fun ready()
        fun log(message: String, source: RunDiagnostic? = null)
        fun problem(error: RunDiagnostic, terminal: Boolean)
        fun ended()
    }

    // The remote process can outlive the Lua UI captured by the callback.
    private class RunReply(activity: ComponentActivity, private val file: File, private val pack: Boolean,
                           output: Consumer<String>?, events: RunEvents?, callback: Consumer<RunDiagnostic>) :
        ResultReceiver(Handler(Looper.getMainLooper())), DefaultLifecycleObserver {
        private val owner = WeakReference(activity)
        private var listener: Consumer<RunDiagnostic>? = callback
        private var stream: Consumer<String>? = output
        private val session = events?.let { WeakReference(it) }
        private var ready = false
        // Builder may report more artifacts after the snapshot has been released.
        // Only the active editor owns this sink. Never retain the plan or screen via Binder.
        private var artifacts: WeakReference<Consumer<String>>? = null
        private var completed = false

        fun detach() {
            listener = null
            stream = null
            owner.get()?.lifecycle?.removeObserver(this)
        }

        // The receiver may still need to open the snapshot after a configuration change.
        override fun onDestroy(owner: LifecycleOwner) = detach()

        override fun onReceiveResult(code: Int, data: Bundle?) {
            if (completed) {
                val screen = owner.get() ?: return
                if (code == 0 && !screen.isFinishing && !screen.isDestroyed &&
                    data?.getString("nelua.stage") in setOf("resign", "export"))
                    data?.getString("nelua.output")?.let { artifacts?.get()?.accept(it) }
                return
            }
            // Only the final response releases the URI and the diagnostic callback.
            fun diagnostic() = RunDiagnostic.read { key ->
                if (data?.containsKey(key) == true) data.getString(key).orEmpty() else null
            }
            if (code == 2 || code == 3) {
                if (pack) return
                val sink = session?.get()
                if (sink == null) {
                    val screen = owner.get() ?: return
                    if (screen.isFinishing || screen.isDestroyed) return
                }
                val plain = data?.getString("nelua.output")
                when {
                    code == 3 -> if (sink != null) sink.problem(diagnostic(), false) else listener?.accept(diagnostic())
                    data?.getString("nelua.stage") == "ready" -> if (!ready) {
                        ready = true
                        if (sink != null) sink.ready() else stream?.accept("页面已就绪")
                    }
                    plain != null -> if (sink != null) sink.log(plain) else stream?.accept(plain)
                    data?.containsKey("nelua.diagnostic") == true -> diagnostic().let { sink?.log(it.message(), it) }
                }
                return
            }
            completed = true
            file.delete()
            session?.get()?.let { sink ->
                detach()
                if (code == 1) sink.problem(diagnostic(), true) else sink.ended()
                return
            }
            val reply = listener ?: return
            val terminal = stream
            if (pack && code == 0 && terminal != null && data?.getString("nelua.stage") == "build")
                artifacts = WeakReference(terminal)
            detach()
            val screen = owner.get() ?: return
            if (screen.isFinishing || screen.isDestroyed) return
            if (code == 1)
                reply.accept(diagnostic())
            else terminal?.accept(if (pack) data?.getString("nelua.output") ?: "Builder 已结束，结果请在 Builder 中查看"
                else "运行结束")
        }
    }

    @JvmStatic fun launch(activity: ComponentActivity, plan: Plan, pack: Boolean, callback: Consumer<String>): Boolean =
        launchDiagnostic(activity, plan, pack) { callback.accept(it.message()) }

    internal class PackAppearance(val colors: IntArray, val dark: Boolean)

    internal fun component(pack: Boolean, local: Boolean, runtime: RuntimeProfile): String = when {
        pack -> "com.nekolaska.apk.NeLuaPackActivity"
        !local || runtime == RuntimeProfile.LITE -> "com.nekolaska.runner.RunActivity"
        runtime == RuntimeProfile.MATERIAL -> "com.nekolaska.embedded.SupportRunActivity\$Material"
        else -> "com.nekolaska.embedded.SupportRunActivity\$AndroidX"
    }

    internal fun launchDiagnostic(activity: ComponentActivity, plan: Plan, pack: Boolean,
                                  output: Consumer<String>? = null,
                                  appearance: PackAppearance? = null,
                                  events: RunEvents? = null,
                                  callback: Consumer<RunDiagnostic>): Boolean {
        val target = target(activity.packageName, pack, embedded())
        val local = target == activity.packageName
        val component = component(pack, local, plan.runtime)
        val file = plan.file ?: return false
        val nativeInput = activity.packageName == RunSnapshot.NATIVE_IDE
        if (nativeInput != (plan.contract == RunSnapshot.DIRECT_CONTRACT)) {
            plan.discard()
            callback.accept(RunDiagnostic.from("工程快照协议与当前 IDE 不一致，请重新生成快照"))
            return true
        }
        val pm = activity.packageManager
        val receiver = RunReply(activity, file, pack, output, events, callback)
        try {
            if (!local && pm.checkSignatures(activity.packageName, target) != PackageManager.SIGNATURE_MATCH) {
                plan.discard()
                return false
            }
            val endpoint = ComponentName(target, component)
            if (!local) {
                @Suppress("DEPRECATION")
                val info = pm.getActivityInfo(endpoint, PackageManager.GET_META_DATA)
                if (!compatible(plan.contract, info.metaData?.getString(RunSnapshot.CONTRACT_KEY),
                        info.metaData?.getBoolean(RunSnapshot.NATIVE_INPUT) == true)) {
                    plan.discard()
                    callback.accept(RunDiagnostic.from("请更新配套的 " + (if (pack) "Builder" else "Runner") +
                        "，当前 IDE 需要协议 " + plan.contract + (if (nativeInput) " 及原生工程入口" else "")))
                    return true
                }
            }
            val uri = FileProvider.getUriForFile(activity, activity.packageName + ".fileprovider", file)
            activity.lifecycle.addObserver(receiver)
            activity.startActivity(Intent().apply {
                setComponent(endpoint)
                putExtra(RunSnapshot.CONTRACT_KEY, plan.contract)
                setData(uri)
                // Both IDE processes share the UID. Only companion packages need a grant.
                if (!local) addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                putExtra("reply", remote(receiver))
                if (output != null || events != null) putExtra("nelua.output", true)
                if (pack && local && appearance != null) {
                    putExtra("nelua.colors", appearance.colors)
                    putExtra("nelua.dark", appearance.dark)
                }
                if (!pack) putExtra("nelua.storageScope", plan.storageScope)
            })
            return true
        } catch (_: PackageManager.NameNotFoundException) {
            plan.discard()
            return false
        } catch (_: RuntimeException) {
            receiver.detach()
            plan.discard()
            return false
        }
    }
}
