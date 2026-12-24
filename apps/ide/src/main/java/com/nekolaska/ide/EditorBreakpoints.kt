package com.nekolaska.ide

import com.nekolaska.editor.LuaDefinitions

/** Session-local, one-based lines. Never match a line number against a different draft. */
internal class EditorBreakpoints {
    companion object { const val LIMIT = 256 }
    private data class Marks(val version: String, val lines: Set<Int>)
    data class Launch(val id: Long, val points: Map<String, Set<Int>>, val stale: Set<String>, val capacity: Int)
    private val files = mutableMapOf<String, Marks>()
    private var sequence = 0L
    private var pending: Map<String, String>? = null

    private fun version(source: String) = LuaDefinitions.draftVersion(source.toByteArray())
    fun contains(path: String) = path in files
    fun lines(path: String, source: String): Set<Int> {
        val marks = files[path] ?: return emptySet()
        return if (marks.version == version(source)) marks.lines else emptySet()
    }

    fun toggle(path: String, source: String, line: Int): Boolean {
        require(line > 0)
        val key = version(source)
        val current = files[path]?.takeIf { it.version == key }?.lines.orEmpty()
        val next = if (line in current) current - line else current + line
        if (next.size + files.filterKeys { it != path }.values.sumOf { it.lines.size } > LIMIT) return false
        if (next.isEmpty()) files.remove(path) else files[path] = Marks(key, next)
        return true
    }

    fun forget(path: String) {
        files.keys.removeAll { it == path || it.startsWith("$path/") }
    }

    fun prepare(sources: Map<String, String>): Launch {
        pending = sources
        val selected = mutableMapOf<String, Set<Int>>()
        val stale = mutableSetOf<String>()
        var capacity = LIMIT
        for ((path, marks) in files) {
            val source = sources[path]
            when {
                source == null -> capacity -= marks.lines.size
                marks.version == version(source) -> selected[path] = marks.lines
                else -> stale.add(path)
            }
        }
        return Launch(++sequence, selected, stale, capacity)
    }

    fun finish(id: Long, result: Map<String, Set<Int>>) {
        val sources = pending ?: return
        if (id != sequence) return
        pending = null
        val next = files.filterKeys { it !in sources }.toMutableMap()
        for ((path, lines) in result) {
            val text = sources[path] ?: return
            if (lines.isEmpty()) continue
            val last = text.lineSequence().count()
            if (lines.any { it !in 1..last }) return
            next[path] = Marks(version(text), lines.toSet())
        }
        if (next.values.sumOf { it.lines.size } > LIMIT) return
        files.clear()
        files.putAll(next)
    }
}
