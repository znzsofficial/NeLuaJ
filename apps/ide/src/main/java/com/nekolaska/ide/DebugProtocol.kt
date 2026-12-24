package com.nekolaska.ide

import com.nekolaska.embedded.ScriptDebugSession

/** Each connection has a private reply address. Within it arg2 identifies the pause. */
internal object DebugProtocol {
    const val START = 1
    const val PAUSED = 2
    const val STEP = 3
    const val RESUME = 4
    const val STOP = 5
    const val ENDED = 6
    const val OVER = 7
    const val OUT = 8
    const val MAX_FRAMES = 16
    private const val MAX_LOCALS = 16
    private const val FRAME_UNITS = 6144

    fun fromVm(frame: ScriptDebugSession.Frame): DebugFrame {
        fun local(item: ScriptDebugSession.Local): DebugLocal = DebugLocal(item.name, item.type, item.value,
            item.children.map(::local))
        return DebugFrame(frame.path, frame.line, frame.locals.map(::local), frame.invocation,
            frame.declarations, frame.localsTruncated)
    }

    // Header: invocation, partial flag. Only complete declaration + tree pairs are sent.
    fun encode(frame: DebugFrame): ArrayList<String> {
        val fields = arrayListOf(frame.invocation.toString(), if (frame.truncated) "1" else "0")
        var left = FRAME_UNITS
        fun record(item: DebugLocal) {
            left -= item.name.length + item.type.length + item.value.length + 16
            fields.add(item.name); fields.add(item.type); fields.add(item.value)
            fields.add(item.children.size.toString())
            item.children.forEach(::record)
        }
        for ((i, item) in frame.locals.withIndex()) {
            val start = fields.size
            left -= 8
            fields.add(frame.declarations[i].toString())
            record(item)
            if (left < 0 || i >= MAX_LOCALS) {
                fields.subList(start, fields.size).clear()
                fields[1] = "1"
                break
            }
        }
        return fields
    }

    fun decode(site: String, fields: List<String>): DebugFrame {
        var index = 2
        fun read(depth: Int): DebugLocal? {
            if (depth > 2 || index + 4 > fields.size) return null
            val start = index
            index += 4
            val count = fields[start + 3].toIntOrNull()?.takeIf { it in 0..9 } ?: return null
            if (count > 0 && fields[start + 1] != "table") return null
            val children = List(count) { read(depth + 1) ?: return null }
            return DebugLocal(fields[start], fields[start + 1], fields[start + 2], children)
        }
        val locals = mutableListOf<DebugLocal>()
        val declarations = mutableListOf<Int>()
        var partial = fields.getOrNull(1) != "0"
        while (index < fields.size) {
            val id = fields[index++].toIntOrNull()
            val item = read(0)
            if (locals.size == MAX_LOCALS || id == null || id < 0 || id in declarations || item == null) {
                partial = true
                break
            }
            declarations.add(id)
            locals.add(item)
        }
        return DebugFrame(site.substringBeforeLast(':'), site.substringAfterLast(':').toIntOrNull() ?: 0,
            locals, fields.firstOrNull()?.toLongOrNull() ?: 0, declarations, partial)
    }
}
