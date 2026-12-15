package com.nekolaska.language

/** File opt-in shared by the IDE and project compiler. No disk access or VM state. */
object NeLuaSource {
    private const val HEADER = "--!nelua"
    @JvmStatic fun enabled(source: String): Boolean {
        val at = if (source.startsWith('\uFEFF')) 1 else 0
        return source.startsWith(HEADER, at) && source.getOrNull(at + HEADER.length) in listOf(null, '\r', '\n')
    }

    data class Preview(val code: String?, val error: String?)

    @JvmStatic fun preview(source: String): Preview {
        require(enabled(source))
        val result = analyze(source)
        if (result.issues.isNotEmpty()) return Preview(null, result.issues.joinToString("\n") {
            "${line(source, it.offset)}: ${it.message}"
        })
        return Preview(result.text.replaceFirst(HEADER, "-- Lua"), null)
    }

    @JvmStatic fun analyze(source: String): ModernLua.Result = checked(source).first

    // A project scan can consume the type facts before dropping this file's tree.
    internal fun checked(source: String): Pair<ModernLua.Result, ModernTypes?> {
        val result = ModernLua.analyze(source)
        val parsed = result.parsed ?: return result to null
        if (result.shapes.isEmpty() && result.annotations.isEmpty() && parsed.returnTypes.isEmpty() && "---@" !in source) return result to null
        return try {
            val types = ModernTypes(result, parsed)
            val issues = types.check()
            result.copy(issues = issues, patternTypes = types.patternTypes.toMap()) to types
        } catch (_: IllegalStateException) {
            result.copy(issues = listOf(ModernLua.Issue(0, "类型分析未完成，请检查声明或拆分文件"))) to null
        } catch (_: StackOverflowError) {
            result.copy(issues = listOf(ModernLua.Issue(0, "类型分析嵌套过深"))) to null
        }
    }

    @JvmStatic fun line(source: String, offset: Int): Int {
        var row = 1
        var i = 0
        while (i < offset && i < source.length) {
            val c = source[i++]
            if (c == '\r' || c == '\n') {
                row++
                if (source.getOrNull(i) == (if (c == '\r') '\n' else '\r')) i++
            }
        }
        return row
    }
}
