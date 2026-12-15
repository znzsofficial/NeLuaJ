package com.nekolaska.language

/** Lua integers and floats are disjoint runtime tags. Neither implies a Java primitive width. */
internal object LuaPrimitives {
    private val aliases = mapOf(
        "String" to "string", "Boolean" to "boolean", "Number" to "number",
        "Int" to "integer", "Integer" to "integer", "Float" to "float",
        "Table" to "table", "Function" to "function"
    )
    private val numeric = setOf("number", "integer", "float")
    private val arithmetic = setOf("+", "-", "*", "//", "%")
    private val builtin = numeric + setOf("nil", "boolean", "string", "table", "function")

    fun canonical(input: String): String {
        val base = aliases[input.removeSuffix("?")] ?: return input
        return if (input.endsWith('?')) "$base?" else base
    }

    fun isBuiltin(input: String) = canonical(input) in builtin

    fun operationType(input: String): String =
        canonical(input).let { if (it in numeric) "number" else it }

    fun incompatible(expected: String, actual: String): Boolean {
        if (expected == actual || expected !in builtin || actual !in builtin) return false
        // A number annotation alone does not prove which tag the value has.
        return !(expected in numeric && actual in numeric && ("number" == expected || "number" == actual))
    }

    fun literal(raw: String): String {
        // The lexer literal hint is a Double and loses low bits. Lua wraps hex integers
        // modulo 2^64 but promotes decimal overflow to a float.
        if (raw.startsWith("0x", ignoreCase = true)) {
            if (raw.length > 2 && raw.drop(2).all { it.digitToIntOrNull(16) != null }) return "integer"
            return if (raw.contains('.') || raw.contains('p', ignoreCase = true)) "float" else "number"
        }
        if (raw.toLongOrNull() != null) return "integer"
        return if (raw.toDoubleOrNull() != null) "float" else "number"
    }

    fun unary(op: String, value: String?): String? = when {
        op == "not" -> "boolean"
        op == "-" && value in numeric -> value
        op == "~" && value in numeric -> "integer"
        else -> null
    }

    fun binary(op: String, left: String?, right: String?): String? {
        if (left !in numeric || right !in numeric) return null
        return when (op) {
            "/", "^" -> "float"
            "&", "|", "~", "<<", ">>" -> "integer"
            in arithmetic -> when {
                left == "float" || right == "float" -> "float"
                left == "integer" && right == "integer" -> "integer"
                else -> "number"
            }
            else -> null
        }
    }
}
