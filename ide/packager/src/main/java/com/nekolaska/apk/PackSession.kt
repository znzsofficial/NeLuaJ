package com.nekolaska.apk

import android.os.Bundle
import androidx.lifecycle.lifecycleScope
import com.nekolaska.config.ProjectBitmap
import com.nekolaska.language.RunDiagnostic
import com.nekolaska.language.RunSnapshot
import com.nekolaska.apk.PackReceipt.Stage
import kotlin.coroutines.resume
import kotlinx.coroutines.*

/** One lifecycle-bound attempt. A recreated page may only recover a verified receipt. */
internal class PackSession(private val host: NeLuaPackActivity, private val page: PackPage,
                           private val send: (Int, Bundle?) -> Unit) {
    var receipt: PackReceipt? = null
        private set
    private var restoring: Bundle? = null
    private var task: Job? = null
    private val flow = PackFlow()
    private val closed get() = host.isFinishing || host.isDestroyed

    fun save(out: Bundle) {
        (receipt?.save() ?: restoring)?.let { saved ->
            page.completedTimes()?.let { saved.putLongArray("stepMs", it) }
            out.putBundle("nelua.receipt", saved)
        }
    }

    fun publish(result: PhonePack.Result, userSigned: Boolean = false) {
        val accepted = PackReceipt(result, userSigned)
        page.result(accepted)
        receipt = accepted
    }

    fun cancel() {
        if (task?.isActive != true) return
        if (!flow.cancel()) return
        page.cancelling()
        task?.cancel()
    }

    private fun restore(state: Bundle) {
        val saved = state.getBundle("nelua.receipt")
        if (saved == null) {
            page.stopped("打包会话已中断", "请从 IDE 重新发起打包。")
            return
        }
        restoring = saved
        page.busy("正在核对 APK 和签名")
        host.lifecycleScope.launch {
            try {
                val restored = withContext(Dispatchers.IO) {
                    val job = coroutineContext
                    PackReceipt.restore(host.cacheDir, saved) { job.ensureActive() }
                }
                if (!closed) {
                    page.restoreTimes(saved.getLongArray("stepMs"))
                    publish(restored.result, restored.userSigned)
                    page.notice("已恢复 APK。请重新选择中断的操作。")
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (!closed) page.stopped("无法恢复 APK", "文件已失效或校验失败，请重新打包。")
            } finally {
                restoring = null
            }
        }
    }

    fun start(state: Bundle?) {
        if (state != null) return restore(state)
        val source = host.intent.data
        val contract = host.intent.getStringExtra(RunSnapshot.CONTRACT_KEY)
        page.running(flow.step, ::cancel)
        task = host.lifecycleScope.launch {
            var failure: Bundle? = null
            try {
                withContext(Dispatchers.IO) {
                    require(source != null && source.scheme == "content") { "需要来自 IDE 的工程快照" }
                    require(contract == RunSnapshot.DIRECT_CONTRACT && source.authority == "${host.packageName}.fileprovider") {
                        "仅支持当前 IDE 的原生工程快照"
                    }
                    RunSnapshot.checkInput(contract, source.authority, source.path)
                    val snapshot = requireNotNull(host.contentResolver.openInputStream(source)).buffered().use { RunSnapshot.read(it) }
                    ensureActive()
                    withContext(Dispatchers.Main.immediate) {
                        if (closed || !flow.advance(PackStep.CONFIG)) throw CancellationException()
                        page.running(flow.step, ::cancel)
                    }
                    val result = PhonePack.build(host.applicationContext, snapshot, progress = { step ->
                        withContext(Dispatchers.Main.immediate) {
                            if (closed || !flow.advance(step)) throw CancellationException()
                            page.running(step, ::cancel)
                        }
                    }) { config ->
                        val plan = compilationPlan(config.selection)
                        // Sample only the display image. The packager verifies original icon bytes separately.
                        val preview = config.icon?.let { path -> snapshot[path] }?.let { bytes ->
                            try { ProjectBitmap.decode(bytes, 256 * 256).bitmap }
                            catch (_: java.io.IOException) { null }
                        }
                        withContext(Dispatchers.Main.immediate) {
                            if (closed || !flow.confirm()) throw CancellationException()
                            suspendCancellableCoroutine<Unit> { pending ->
                                page.confirm(config, plan, preview, ::cancel) {
                                    if (pending.isActive && flow.accept()) pending.resume(Unit)
                                }
                            }
                        }
                    }
                    // A cancelled dispatcher handoff can discard a successful return value.
                    // Keep ownership on IO until the main thread accepts this exact APK.
                    var published = false
                    try {
                        withContext(Dispatchers.Main.immediate) {
                            ensureActive()
                            if (closed) throw CancellationException()
                            publish(result)
                            published = true
                            flow.complete()
                        }
                    } finally {
                        if (!published) result.apk.delete()
                    }
                }
            } catch (ex: Exception) {
                if (ex is CancellationException || !isActive || closed) {
                    if (!closed && receipt == null) page.stopped("打包已取消")
                    if (ex is CancellationException) throw ex
                    return@launch
                }
                val diagnostic = RunDiagnostic.from(ex)
                failure = Bundle().also { diagnostic.write(it::putString) }
                page.stopped("打包失败", flow.failure(diagnostic))
            } finally {
                flow.complete()
                val summary = if (failure == null && host.wantsOutput)
                    receipt?.output(Stage.BUILD) ?: Bundle().apply { putString("nelua.output", "打包已取消") }
                else null
                send(if (failure == null) 0 else 1, failure ?: summary)
            }
        }
    }
}
