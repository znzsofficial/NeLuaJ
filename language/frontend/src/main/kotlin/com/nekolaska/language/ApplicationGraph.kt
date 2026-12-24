package com.nekolaska.language

import java.util.Collections
import java.util.TreeMap
import java.util.TreeSet

/** One snapshot's module identities. Ordering is by the exact require name,
 * matching the independent BundleReader check, not by the source filename. */
class ApplicationGraph(paths: Collection<String?>) {
    data class Problem(val path: String, val message: String, val description: String)

    val modules: Map<String, String>
    val problems: List<Problem>

    init {
        val ordered = TreeMap<String, String>()
        val errors = mutableListOf<Problem>()
        if (paths.size > ApplicationModules.MAX_MODULES) {
            errors.add(Problem("", "Too many modules", "模块超过 ${ApplicationModules.MAX_MODULES} 个"))
        } else {
            val files = TreeSet(String.CASE_INSENSITIVE_ORDER)
            val names = TreeSet(String.CASE_INSENSITIVE_ORDER)
            for (path in paths.map { it.orEmpty() }.sorted()) {
                val name = ApplicationModules.name(path)
                when {
                    name == null || path.startsWith("assets/") ->
                        errors.add(Problem(path, "Invalid module path", "模块路径无效"))
                    !files.add(path) || !names.add(name) ->
                        errors.add(Problem(path, "Duplicate module $name", "重复模块 $name"))
                    else -> ordered[name] = path
                }
            }
            if ("main" !in ordered)
                errors.add(Problem("", "Missing module main", "缺少入口模块 main"))
        }
        modules = Collections.unmodifiableMap(ordered)
        problems = Collections.unmodifiableList(errors)
    }

    /** Null denotes a dynamic import. Never infer aliases or silently change case. */
    fun dependency(name: String?): Problem? = when {
        name == null -> Problem("", "Expected a static module name", "require 需要静态模块名")
        name !in modules -> Problem("", "Missing module $name", "缺少模块 $name")
        else -> null
    }

    fun index(): String {
        check(problems.isEmpty()) { "Cannot publish an invalid module graph" }
        return modules.values.joinToString("\n", postfix = "\n")
    }

    /** One counter per representation. Source bytes and emitted bytes have
     * independent limits; never count UTF-16 code units as UTF-8 bytes. */
    class Budget {
        private var remaining = ApplicationModules.MAX_BYTES

        fun take(size: Int): Boolean {
            if (size !in 0..LuaLexer.MAX_BYTES || size > remaining) return false
            remaining -= size
            return true
        }

        fun take(source: String?): Boolean =
            source != null && source.length <= LuaLexer.MAX_BYTES &&
                Charsets.UTF_8.newEncoder().canEncode(source) && take(source.toByteArray().size)
    }
}
