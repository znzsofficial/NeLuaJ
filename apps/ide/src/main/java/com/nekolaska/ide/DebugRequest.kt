package com.nekolaska.ide

import android.os.Bundle

/** Text only, even for dependencies. The isolated service compiles and validates each new session. */
internal data class DebugRequest(val entry: String, val sources: Map<String, String>, val project: Boolean) {
    fun encode() = Bundle().apply {
        putString("entry", entry)
        putBoolean("project", project)
        putBundle("sources", Bundle().apply { sources.forEach { (file, text) -> putString(file, text) } })
    }

    companion object {
        fun decode(input: Bundle): DebugRequest {
            val files = requireNotNull(input.getBundle("sources"))
            return DebugRequest(requireNotNull(input.getString("entry")),
                files.keySet().associateWith { requireNotNull(files.getString(it)) }, input.getBoolean("project"))
        }

        fun points(values: Map<String, Set<Int>>) = Bundle().apply {
            values.forEach { (file, lines) -> if (lines.isNotEmpty()) putIntArray(file, lines.toIntArray()) }
        }

        fun breakpoints(bundle: Bundle?) = bundle?.keySet()?.associateWith {
            requireNotNull(bundle.getIntArray(it)).toMutableSet()
        }?.toMutableMap() ?: mutableMapOf()
    }
}
