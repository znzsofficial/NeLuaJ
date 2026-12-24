package com.nekolaska.apk

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.ResultReceiver
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.nekolaska.apk.PackReceipt.Stage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Private IDE process. Only accept this install's native snapshot provider. */
class NeLuaPackActivity : ComponentActivity() {
    private lateinit var page: PackPage
    private lateinit var session: PackSession
    private val receipt get() = session.receipt
    private val artifact get() = receipt?.result
    @Suppress("DEPRECATION")
    private val reply by lazy { intent.getParcelableExtra<ResultReceiver>("reply") }
    internal val wantsOutput by lazy { intent.getBooleanExtra("nelua.output", false) }
    private val signing = SigningUi(this)
    private var working = false
    internal val activeResult get() = artifact != null && !isFinishing && !isDestroyed
    private val mime = "application/vnd.android.package-archive"
    // In-flight user authorizations never transfer to a restored or newly signed artifact.
    private var awaitingPermission: PackReceipt? = null
    private var awaitingExport: PackReceipt? = null
    private val installPermission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val requested = awaitingPermission
        awaitingPermission = null
        if (!activeResult || requested !== receipt) return@registerForActivityResult
        if (packageManager.canRequestPackageInstalls()) install() else notice("未授权安装，可导出 APK")
    }
    private val export = registerForActivityResult(ActivityResultContracts.CreateDocument(mime)) { uri ->
        val requested = awaitingExport ?: return@registerForActivityResult
        awaitingExport = null
        if (requested !== receipt) return@registerForActivityResult
        val result = requested.result
        if (uri != null) action("正在校验和导出 APK…", "导出失败，请检查原 APK 和目标位置") {
            val verified = withContext(Dispatchers.IO) {
                val job = coroutineContext
                requireDocument(uri)
                check(sha256(result.apk) { job.ensureActive() } == result.hash)
                val handoff = DocumentHandoff(result.apk.length(), result.hash)
                requireNotNull(contentResolver.openOutputStream(uri, "wt")).use { output ->
                    result.apk.inputStream().use { input -> handoff.write(input, output) { job.ensureActive() } }
                }
                handoff.verify({ job.ensureActive() }) { contentResolver.openInputStream(uri) }
            }
            when (verified) {
                DocumentHandoff.Status.VERIFIED -> {
                    notice("已导出并核验 APK")
                    if (wantsOutput) send(0, requested.output(Stage.EXPORT))
                }
                DocumentHandoff.Status.DIFFERENT ->
                    notice("导出的文件与已验证 APK 不一致，请勿安装或分发。请换一个位置重新导出。")
                DocumentHandoff.Status.UNREADABLE ->
                    notice("APK 已写入，但无法回读。请在打包摘要中核对 APK SHA-256，或换一个位置重新导出。")
            }
        }
    }

    private fun send(code: Int, message: Bundle?) {
        // The calling IDE may already be gone. Delivery never owns the local result.
        try { reply?.send(code, message) } catch (_: RuntimeException) { }
    }

    internal fun action(title: String, failed: String, work: suspend () -> Unit): Boolean {
        if (working || !activeResult) return false
        working = true
        notice(title)
        page.working(true)
        lifecycleScope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            try {
                work()
            } catch (ex: CancellationException) {
                throw ex
            } catch (_: Exception) {
                // Neither provider errors nor key-store exceptions belong in logs or IDE replies.
                notice(failed)
            } finally {
                working = false
                page.working(false)
            }
        }
        return true
    }

    internal fun notice(message: String) = page.notice(message)

    internal fun requireDocument(uri: Uri) {
        require(uri.scheme == "content" && !uri.authority.isNullOrEmpty() &&
            uri.authority != "$packageName.fileprovider")
    }

    internal suspend fun resign(key: PhoneSigning) {
        val previous = requireNotNull(artifact)
        withContext(Dispatchers.IO) {
            val result = PhonePack.resign(applicationContext, previous, key)
            try {
                withContext(Dispatchers.Main.immediate) {
                    ensureActive()
                    if (isFinishing || isDestroyed) throw CancellationException()
                    session.publish(result, userSigned = true)
                    if (wantsOutput) send(0, receipt?.output(Stage.RESIGN))
                }
            } finally {
                if (artifact === result) previous.apk.delete() else result.apk.delete()
            }
        }
    }

    private fun install() {
        val result = artifact ?: return
        action("正在检查安装兼容性…", "无法验证 APK 或启动安装器，可导出 APK") {
            val reason = withContext(Dispatchers.IO) {
                val job = coroutineContext
                UpgradeCheck.blockReason(applicationContext, result) { job.ensureActive() }
            }
            if (reason != null) {
                notice(reason)
                return@action
            }
            if (!packageManager.canRequestPackageInstalls()) {
                awaitingPermission = receipt
                installPermission.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
                notice("请授权安装 APK")
                return@action
            }
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", result.apk)
            startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            notice("已打开系统安装器")
        }
    }

    private fun exportApk(accepted: PackReceipt) {
        if (receipt !== accepted || working) return
        val app = accepted.result.identity
        val suffix = if (accepted.userSigned) "signed" else "test"
        awaitingExport = accepted
        try { export.launch("${app.packageName}-${app.versionCode}-$suffix.apk") }
        catch (_: Exception) { awaitingExport = null; notice("无法打开系统文件选择器") }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        session.save(outState)
        super.onSaveInstanceState(outState)
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        page = PackPage(this, ::install, ::exportApk, signing::open, signing::generate)
        session = PackSession(this, page, ::send)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (page.collapseLog()) return
                session.cancel()
                finish()
            }
        })
        session.start(state)
    }

    override fun onDestroy() {
        page.close()
        signing.close()
        super.onDestroy()
    }
}
