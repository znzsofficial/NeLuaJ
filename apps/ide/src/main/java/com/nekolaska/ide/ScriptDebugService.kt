package com.nekolaska.ide

import android.app.Service
import android.content.Intent
import android.os.*
import com.nekolaska.embedded.ScriptDebugSession

/** This component runs in an isolated UID. The protocol carries only text, line
 * numbers and controls. No path is opened and no Java/VM object crosses Binder. */
class ScriptDebugService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private val mailbox = Messenger(Handler(Looper.getMainLooper()) { receive(it); true })
    private var client: Messenger? = null
    private var session: ScriptDebugSession? = null
    private var epoch = 0
    private var pause = 0
    private var waiting = false
    private var stopping = false
    private val deadline = Runnable {
        // An unresponsive native call cannot be interrupted by a Lua hook.
        if (session != null && applicationInfo.uid != Process.myUid()) Process.killProcess(Process.myPid())
    }

    override fun onBind(intent: Intent) = mailbox.binder

    private fun receive(message: Message) {
        val peer = message.replyTo ?: return
        if (stopping) return
        if (client != null && client != peer) return
        if (message.what == DebugProtocol.START && session == null) {
            client = peer
            val generation = ++epoch
            val input = message.data
            try {
                val request = DebugRequest.decode(input)
                val points = DebugRequest.breakpoints(input.getBundle("points"))
                val worker = ScriptDebugSession(request.entry, request.sources, points, request.project, { snap ->
                    val info = Bundle().apply {
                        putString("path", snap.path)
                        putStringArrayList("frames", ArrayList(snap.frames.take(DebugProtocol.MAX_FRAMES).map { frame ->
                            "${frame.path.take(240)}:${frame.line}"
                        }))
                        snap.frames.take(DebugProtocol.MAX_FRAMES).forEachIndexed { i, frame ->
                            putStringArrayList("locals$i", DebugProtocol.encode(DebugProtocol.fromVm(frame)))
                        }
                        putBoolean("truncated", snap.framesTruncated)
                    }
                    main.post {
                        if (generation == epoch && session != null && !stopping) {
                            main.removeCallbacks(deadline)
                            waiting = true
                            pause++
                            send(DebugProtocol.PAUSED, snap.line, info)
                        }
                    }
                }, { result ->
                    main.post { if (generation == epoch && !stopping) finish(result) }
                })
                session = worker
                main.postDelayed(deadline, 10_000)
                worker.start()
            } catch (e: Exception) { finish(e.message ?: "无法启动虚拟机") }
        } else {
            val worker = session ?: return
            when (message.what) {
                DebugProtocol.STEP, DebugProtocol.OVER, DebugProtocol.OUT, DebugProtocol.RESUME -> {
                    if (!waiting || message.arg2 != pause) return
                    waiting = false
                    val ok = when (message.what) {
                        DebugProtocol.STEP -> worker.step()
                        DebugProtocol.OVER -> worker.stepOver()
                        DebugProtocol.OUT -> worker.stepOut()
                        else -> worker.resume()
                    }
                    if (ok) main.postDelayed(deadline, 10_000) else finish("无法继续本次调试")
                }
                DebugProtocol.STOP -> {
                    stopping = true
                    val generation = epoch
                    main.removeCallbacks(deadline)
                    main.postDelayed(deadline, 10_000)
                    worker.stopWhenReleased {
                        main.post { if (generation == epoch) finish("已停止") }
                    }
                }
            }
        }
    }

    private fun send(kind: Int, line: Int, data: Bundle) {
        try {
            client?.send(Message.obtain(null, kind, line, pause).apply { this.data = data })
        } catch (_: RemoteException) { clear() }
    }

    private fun finish(text: String) {
        send(DebugProtocol.ENDED, session?.errorLine() ?: 0, Bundle().apply {
            putString("output", text.take(4096))
            putString("path", session?.errorPath())
        })
        clear()
    }

    private fun clear() {
        epoch++
        pause = 0
        waiting = false
        stopping = false
        main.removeCallbacks(deadline)
        session?.close()
        session = null
        client = null
    }

    override fun onUnbind(intent: Intent): Boolean {
        clear()
        return false
    }

    override fun onDestroy() {
        clear()
        super.onDestroy()
    }
}
