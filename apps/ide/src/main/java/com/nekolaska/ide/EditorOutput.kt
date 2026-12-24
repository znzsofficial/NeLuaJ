package com.nekolaska.ide

import com.nekolaska.editor.NeLuaRun
import com.nekolaska.language.RunDiagnostic
import java.io.File

/** Latest launch only. The active receiver owns a location lookup until the terminal event. */
internal class EditorOutput {
    enum class Failure(val title: String) { START("启动失败"), CALLBACK("回调异常") }

    companion object {
        fun startupDetail(message: String, trustedJava: Boolean, synchronousUi: Boolean): String {
            if (!trustedJava || synchronousUi || "android.content.Context" !in message ||
                "NullPointerException" !in message || "on a null object reference" !in message ||
                "android.content.Context.getResources()" !in message) return message
            return "控件收到空的 Context。当前为协程页面，若使用了全局 activity，请核对页面模式。" +
                "协程页面可用 ui.inflate；原生同步页面需在 nelua.json 启用 experimentalSyncUi。\n$message"
        }

        const val MAX_EVENTS = 128
        const val MAX_EVENT_UNITS = 4096
        const val MAX_UNITS = 32 * 1024
        private val digestLine = Regex("用户代码 SHA-256\\s+([0-9a-fA-F]{64})")

        fun digest(detail: String): String? = detail.lineSequence().drop(1).firstOrNull()
            ?.let { digestLine.matchEntire(it.trim())?.groupValues?.get(1) }

        fun copyText(rows: List<ProblemRows.Row>) = rows.joinToString("\n") { it.detail }

        /** Preserve chronology for filtering/copy. Reveal a new error even when it is
         * followed by a summary in the same frame, without repeatedly stealing scroll. */
        fun focus(previous: List<ProblemRows.Row>, visible: List<ProblemRows.Row>,
                  reset: Boolean, following: Boolean): Int? {
            if (visible.isEmpty()) return null
            val error = visible.indexOfLast { it.error }
            if (error < 0) return if (reset || following) visible.lastIndex else null
            if (reset || previous.lastOrNull { it.error }?.label != visible[error].label) return error
            return null
        }
    }

    data class Filter(val text: String = "", val errorsOnly: Boolean = false) {
        val active get() = text.isNotEmpty() || errorsOnly
    }

    var filter = Filter()
        private set

    fun applyFilter(id: Long, value: Filter): Boolean {
        if (id != run) return false
        filter = value.copy(text = value.text.trim().take(MAX_EVENT_UNITS))
        return true
    }

    private data class Event(val number: Long, val text: String, val hit: NeLuaRun.Location?, val error: Boolean,
                             val failure: Failure?)
    private val events = ArrayDeque<Event>()
    private var active: NeLuaRun.RunEvents? = null
    var changed: (() -> Unit)? = null
    var expanded = false
    var launching = false
        private set
    fun leftEditor() { launching = false }

    /** Main-thread delivery. Identity also rejects late events after exit, even before a rerun. */
    fun connect(id: Long, trusted: Boolean, sync: Boolean,
                locate: (RunDiagnostic) -> NeLuaRun.Location?): NeLuaRun.RunEvents {
        check(id == run && id != 0L && !pack && active == null)
        launching = true
        return object : NeLuaRun.RunEvents {
            private var announced = false
            override fun ready() {
                if (active !== this || announced) return
                announced = true
                append(id, "页面已就绪")
            }
            override fun log(message: String, source: RunDiagnostic?) {
                if (active === this) append(id, message, source?.let(locate), sourceLog = true)
            }
            override fun problem(error: RunDiagnostic, terminal: Boolean) {
                if (active !== this) return
                if (terminal) disconnect()
                val text = if (terminal) startupDetail(error.message(), trusted, sync) else error.message()
                append(id, text, locate(error), failure = if (terminal) Failure.START else Failure.CALLBACK)
            }
            override fun ended() {
                if (active !== this) return
                disconnect()
                append(id, "运行结束")
            }
        }.also { active = it }
    }

    fun disconnect() {
        active = null
        launching = false
    }
    private var pack = false
    /** Only the command survives edits. Repeating it must capture a fresh workspace. */
    val rerunPack: Boolean? get() = if (run == 0L) null else pack
    private var sequence = 0L
    private var units = 0
    var run = 0L
        private set
    var revision: Long? = null
        private set

    fun start(pack: Boolean, revision: Long): Long {
        disconnect()
        run++
        this.pack = pack
        this.revision = revision
        events.clear()
        filter = Filter()
        units = 0
        sequence = 0
        return run
    }

    fun invalidate() {
        revision = null
    }

    /** Switching tabs does not edit the launch inputs. Navigation still checks each target. */
    fun followNavigation(from: Long, to: Long) {
        if (revision == from) revision = to
    }

    fun append(id: Long, message: String, hit: NeLuaRun.Location? = null, error: Boolean = false,
               sourceLog: Boolean = false, failure: Failure? = null): Boolean {
        if (id == 0L || id != run) return false
        val text = if (message.length <= MAX_EVENT_UNITS) message else {
            var end = MAX_EVENT_UNITS - 1
            if (message[end - 1].isHighSurrogate()) end--
            message.take(end) + "…"
        }
        while (events.size >= MAX_EVENTS || units + text.length > MAX_UNITS) {
            units -= events.removeFirst().text.length
        }
        events.addLast(Event(++sequence, text, hit, failure != null || error || (hit != null && !sourceLog), failure))
        units += text.length
        changed?.invoke()
        return true
    }

    fun snapshot(current: Long): ProblemRows {
        if (run == 0L) return ProblemRows("尚无运行或打包输出", emptyList())
        val valid = current == revision
        val visible = events.filter { event ->
            (!filter.errorsOnly || event.error) && event.text.contains(filter.text, ignoreCase = true)
        }
        val title = buildString {
            append(if (pack) "打包输出" else "运行输出").append(" #").append(run)
            if (!valid) append("（旧版本）")
            if (filter.active) append(if (visible.isEmpty()) "，无匹配" else "，匹配 ${visible.size}/${events.size}")
            if (sequence > events.size) append("，仅最近 ").append(events.size).append(" 条")
        }
        return ProblemRows(title, visible.map { event ->
            val hit = event.hit
            val label = buildString {
                append('#').append(event.number)
                if (event.error) append(' ').append(event.failure?.title ?: "错误")
                if (hit != null) {
                    append("  ").append(File(hit.path).name).append(':').append(hit.line)
                    if (hit.column > 0) append(':').append(hit.column)
                    if (!valid) append("（位置已过期）")
                }
            }
            ProblemRows.Row(label, event.text, if (valid) hit else null, event.error)
        })
    }
}
