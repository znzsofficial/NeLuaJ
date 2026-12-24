package com.nekolaska.ide

import android.content.*
import android.os.*

/** One binding and one reply address per run. A late reply from a stopped run
 * cannot advance a replacement session, even when the same file is open. */
internal class DebugConnection(
    private val owner: Context, private val input: DebugRequest, private val points: Bundle,
    private val onPause: (String, Int, List<DebugFrame>, Boolean) -> Unit,
    private val onState: () -> Unit,
    private val onEnd: (String, String?, Int) -> Unit
) : ServiceConnection, AutoCloseable {
    private val state = DebugSessionState()
    val phase get() = state.phase
    private var bound = false
    private var remote: Messenger? = null
    private val timeout = Runnable { end("调试进程响应超时") }
    private val main = Handler(Looper.getMainLooper()) { message ->
        if (bound) receive(message)
        true
    }
    private val replies = Messenger(main)

    fun start() {
        val intent = Intent(owner, ScriptDebugService::class.java)
        bound = try { owner.bindService(intent, this, Context.BIND_AUTO_CREATE) }
        catch (_: SecurityException) { false }
        if (bound) main.postDelayed(timeout, 15000) else end("无法启动隔离调试进程")
    }

    override fun onServiceConnected(name: ComponentName, binder: IBinder) {
        if (!bound || !state.connected()) return
        remote = Messenger(binder)
        onState()
        send(DebugProtocol.START)
    }

    override fun onServiceDisconnected(name: ComponentName) = end("调试进程已退出")
    override fun onBindingDied(name: ComponentName) = end("调试连接已失效")
    override fun onNullBinding(name: ComponentName) = end("调试服务不可用")

    enum class Motion(val command: Int) {
        INTO(DebugProtocol.STEP), OVER(DebugProtocol.OVER), OUT(DebugProtocol.OUT),
        CONTINUE(DebugProtocol.RESUME)
    }

    fun advance(motion: Motion) {
        if (state.advance()) send(motion.command)
    }

    fun stop() {
        if (!state.stop()) return
        onState()
        if (remote == null) end("已停止") else send(DebugProtocol.STOP)
    }

    private fun send(kind: Int) {
        val messenger = remote ?: return
        val command = Message.obtain(null, kind).apply {
            replyTo = replies
            arg2 = state.pause
            if (kind == DebugProtocol.START) {
                data = input.encode().apply { putBundle("points", points) }
            }
        }
        main.removeCallbacks(timeout)
        main.postDelayed(timeout, 15000)
        try { messenger.send(command) }
        catch (_: RemoteException) { end("调试进程连接中断") }
    }

    private fun receive(message: Message) {
        val data = message.data
        when (message.what) {
            DebugProtocol.PAUSED -> {
                if (!state.paused(message.arg2)) return
                main.removeCallbacks(timeout)
                onPause(data.getString("path").orEmpty(), message.arg1,
                    data.getStringArrayList("frames").orEmpty().take(DebugProtocol.MAX_FRAMES).mapIndexed { i, site ->
                        DebugProtocol.decode(site, data.getStringArrayList("locals$i").orEmpty())
                    }, data.getBoolean("truncated"))
            }
            DebugProtocol.ENDED -> end(data.getString("output").orEmpty(), data.getString("path"), message.arg1)
        }
    }

    private fun end(reason: String, file: String? = null, line: Int = 0) {
        if (!state.end()) return
        release(false)
        onEnd(reason, file, line)
    }

    override fun close() {
        if (state.end()) release(true)
    }

    private fun release(cancel: Boolean) {
        if (!bound) return
        bound = false
        if (cancel) send(DebugProtocol.STOP)
        main.removeCallbacksAndMessages(null)
        remote = null
        owner.unbindService(this)
    }
}
