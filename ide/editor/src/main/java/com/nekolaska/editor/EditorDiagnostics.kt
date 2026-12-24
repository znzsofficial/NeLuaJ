package com.nekolaska.editor

/** Snapshot-only data. Offsets are UTF-16. No UI callbacks, VM values or mutable source buffers. */
object EditorDiagnostics {
    const val MAX_MODULE_ISSUES = 64
    const val MAX_SYMBOL = 128

    data class Fix(val start: Int, val expected: String, val replacement: String, val label: String)
    data class Problem @JvmOverloads constructor(val offset: Int, val label: String, val error: Boolean = false,
                                                 val fix: Fix? = null)
    data class MissingMember(val offset: Int, val line: Int, val symbol: String, val relative: String)
    data class Finding(val member: MissingMember, val column: Int, val spec: String,
                       val path: String, val version: String)
    data class Report(val findings: List<Finding>, val checked: Int, val partial: Boolean)
}
