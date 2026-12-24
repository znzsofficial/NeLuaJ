package com.nekolaska.ide

internal data class DebugLocal(val name: String, val type: String, val value: String,
                               val children: List<DebugLocal> = emptyList()) {
    private companion object { val field = Regex("""\["([a-zA-Z_][a-zA-Z_0-9]*)"\]""") }
    fun displayName() = field.matchEntire(name)?.groupValues?.get(1) ?: name
}

internal data class DebugFrame(val path: String, val line: Int, val locals: List<DebugLocal>,
                              val invocation: Long = 0, val declarations: List<Int> = emptyList(),
                              val truncated: Boolean = false) {
    val site get() = "$path:$line"

    companion object {
        fun changes(before: List<DebugFrame>, after: List<DebugFrame>): Set<Int> {
            val current = after.firstOrNull() ?: return emptySet()
            if (current.invocation <= 0) return emptySet()
            val previous = before.firstOrNull { it.invocation == current.invocation && it.path == current.path }
                ?: return emptySet()
            return current.locals.indices.filterTo(mutableSetOf()) { i ->
                val declaration = current.declarations.getOrNull(i) ?: return@filterTo false
                val old = previous.locals.getOrNull(previous.declarations.indexOf(declaration))
                old != null && old.name == current.locals[i].name && old != current.locals[i]
            }
        }
    }
}
