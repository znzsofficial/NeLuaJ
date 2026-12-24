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
        // Normalize only whole type names. java.lang.String must keep its qualifier.
        if ('[' in input || '<' in input || '(' in input) return buildString(input.length) {
            var start = 0
            for (i in input.indices) when (input[i]) {
                '<', '>', ',', '[', ']', '?', '(', ')' -> {
                    if (i > start) append(atomic(input.substring(start, i)))
                    append(input[i])
                    start = i + 1
                }
            }
            if (start < input.length) append(atomic(input.substring(start)))
        }
        val base = aliases[input.removeSuffix("?")] ?: return input
        return if (input.endsWith('?')) "$base?" else base
    }

    private fun atomic(name: String) = aliases[name] ?: name

    fun isBuiltin(input: String) = canonical(input) in builtin

    fun operationType(input: String): String =
        canonical(input).let { if (it in numeric) "number" else it }

    internal fun incompatibleAtoms(expected: String, actual: String): Boolean {
        if (expected == actual) return false
        if (expected !in builtin || actual !in builtin) return false
        // A number annotation alone does not prove which tag the value has.
        return !(expected in numeric && actual in numeric && ("number" == expected || "number" == actual))
    }

    fun literal(raw: String): String {
        // The lexer literal hint is a Double and loses low bits. Lua wraps hex integers
        // modulo 2^64 but promotes decimal overflow to a float.
        if (raw.startsWith("0x", ignoreCase = true)) {
            if (LuaLexer.hexInteger(raw) != null) return "integer"
            return if (raw.contains('.') || raw.contains('p', ignoreCase = true)) "float" else "number"
        }
        if (raw.toLongOrNull() != null) return "integer"
        return if (raw.toDoubleOrNull() != null) "float" else "number"
    }

    fun unary(op: String, value: String?): String? = when {
        op == "#" && value == "string" -> "integer"
        op == "not" -> "boolean"
        op == "-" && value in numeric -> value
        op == "~" && value in numeric -> "integer"
        else -> null
    }

    fun binary(op: String, left: String?, right: String?): String? {
        if (op in comparisons) return "boolean"
        if (op == ".." && (left == "string" || left in numeric) &&
            (right == "string" || right in numeric)) return "string"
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

    private val comparisons = setOf("==", "~=", "<", ">", "<=", ">=")

    fun join(a: SemanticType?, b: SemanticType?): SemanticType? {
        if (a == null || b == null || a === SemanticType.Unknown || b === SemanticType.Unknown) return null
        if (a == b) return a
        val left = a.narrowed(true)
        val right = b.narrowed(true)
        val base = when {
            left === SemanticType.Nil -> right
            right === SemanticType.Nil || left == right -> left
            left is SemanticType.Named && right is SemanticType.Named && left.name in numeric && right.name in numeric ->
                SemanticType.Named("number")
            else -> return null
        }
        return if (a === SemanticType.Nil || b === SemanticType.Nil || a is SemanticType.Nullable || b is SemanticType.Nullable)
            SemanticType.Nullable(base) else base
    }
}
