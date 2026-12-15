package com.nekolaska.language

/** Shared read-only lexical input. [start, end) addresses UTF-16 source units.
 * Token indices stay stable across parsing, binding and source mapping. */
interface LuaToken {
    val text: String
    val kind: String
    /** Both coordinates start at one. Columns count UTF-16 units. */
    val line: Int
    val column: Int
    val literal: Any?
    val start: Int
    val end: Int

    companion object {
        const val MAX_TOKENS = 12_000
    }
}
