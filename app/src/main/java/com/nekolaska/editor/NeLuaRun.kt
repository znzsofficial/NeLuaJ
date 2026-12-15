package com.nekolaska.editor

import androidx.activity.ComponentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ResultReceiver
import android.os.Parcel
import androidx.core.content.FileProvider
import com.nekolaska.language.RunSnapshot
import github.znzsofficial.neluaj.BuildConfig
import java.io.File
import java.lang.ref.WeakReference
import java.util.function.Consumer

/** The Debug build chooses a single runner. Never retry a failed launch with a different VM. */
object NeLuaRun {
    private const val BUILDER = "com.nekolaska.Builder"
    private const val RUNNER = "com.nekolaska.nelua.runner"

    @JvmStatic fun embedded(): Boolean = BuildConfig.NELUA_EMBEDDED

    internal fun target(ide: String, pack: Boolean, internalRunner: Boolean): String = when {
        pack -> BUILDER
        internalRunner -> ide
        else -> RUNNER
    }

    class Plan internal constructor(
        val error: String?, internal val file: File?, private val root: File,
        private val entries: Set<String>, private val versions: Map<File, String>
    ) {
        fun discard() { file?.delete() }
        fun locate(message: String): Location? {
            val match = location.find(message) ?: return null
            val relative = match.groupValues[1]
            if (relative !in entries) return null
            val line = match.groupValues[2].toIntOrNull()?.takeIf { it in 1..131073 } ?: return null
            val target = root.resolve(relative)
            return Location(target.path, line, versions[target])
        }
    }
    data class Location(val path: String, val line: Int, val version: String?)
    private val location = Regex("""^@?([a-zA-Z_][a-zA-Z_0-9/]*\.lua):([0-9]+):""")

    /** Worker only. Never send disk paths or a saved substitute for the current editor text. */
    @JvmStatic fun prepare(cache: String, rootPath: String, current: String, buffer: String): Plan {
        val root = File(rootPath)
        fun failed(reason: String) = Plan(reason, null, root, emptySet(), emptyMap())
        return try {
            val snapshot = NeLuaProject.snapshot(root, File(current), buffer)
            if (snapshot.sources.isEmpty()) return failed(snapshot.report)
            val dir = File(cache, "nelua-runs")
            dir.mkdirs()
            val expiry = System.currentTimeMillis() - 24 * 3600000L
            dir.listFiles()?.filter { it.name.endsWith(".nlr") && it.lastModified() < expiry }?.forEach { it.delete() }
            val temp = File.createTempFile("run-", ".nlr", dir)
            try {
                temp.outputStream().buffered().use { RunSnapshot.write(it, snapshot.sources, snapshot.assets) }
                Plan(null, temp, root, snapshot.sources.keys.toSet(), snapshot.versions)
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

    // The remote process can outlive the Lua UI captured by the callback.
    private class RunReply(activity: ComponentActivity, private val file: File, callback: Consumer<String>) :
        ResultReceiver(Handler(Looper.getMainLooper())), DefaultLifecycleObserver {
        private val owner = WeakReference(activity)
        private var listener: Consumer<String>? = callback

        fun detach() {
            listener = null
            owner.get()?.lifecycle?.removeObserver(this)
        }

        // The receiver may still need to open the snapshot after a configuration change.
        override fun onDestroy(owner: LifecycleOwner) = detach()

        override fun onReceiveResult(code: Int, data: Bundle?) {
            file.delete()
            val reply = listener ?: return
            detach()
            val screen = owner.get() ?: return
            if (code == 1 && !screen.isFinishing && !screen.isDestroyed)
                reply.accept(data?.getString("error") ?: "NeLua error")
        }
    }

    @JvmStatic fun launch(activity: ComponentActivity, plan: Plan, pack: Boolean, callback: Consumer<String>): Boolean {
        val local = !pack && embedded()
        val target = target(activity.packageName, pack, local)
        val component = if (pack) "com.nekolaska.apk.NeLuaPackActivity" else "com.nekolaska.runner.RunActivity"
        val file = plan.file ?: return false
        val pm = activity.packageManager
        val receiver = RunReply(activity, file, callback)
        try {
            if (!local && pm.checkSignatures(activity.packageName, target) != PackageManager.SIGNATURE_MATCH) {
                plan.discard()
                return false
            }
            val uri = FileProvider.getUriForFile(activity, activity.packageName + ".fileprovider", file)
            activity.lifecycle.addObserver(receiver)
            activity.startActivity(Intent().apply {
                setClassName(target, component)
                setData(uri)
                // Both IDE processes share the UID. Only companion packages need a grant.
                if (!local) addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                putExtra("reply", remote(receiver))
            })
            return true
        } catch (_: RuntimeException) {
            receiver.detach()
            plan.discard()
            return false
        }
    }
}
