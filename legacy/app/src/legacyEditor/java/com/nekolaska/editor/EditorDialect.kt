package com.nekolaska.editor

/** Only the archived LuaJ++ host needs per-file preview selection. */
object EditorDialect {
    private const val HEADER = "--!nelua"

    @JvmStatic fun usesNeLua(source: String): Boolean {
        val at = if (source.startsWith('\uFEFF')) 1 else 0
        return source.startsWith(HEADER, at) && source.getOrNull(at + HEADER.length) in listOf(null, '\r', '\n')
    }
}
