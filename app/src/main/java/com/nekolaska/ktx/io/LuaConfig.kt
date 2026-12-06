package com.nekolaska.ktx.io

internal class LuaConfig(
    val assignments: List<LuaAssignment>,
    val returnedTable: LuaTableRange? = null
) {
    private val active = assignments.associateBy { it.key }

    fun assignment(key: String): LuaAssignment? = active[key]
}

internal data class LuaAssignment(
    val key: String,
    val keyStart: Int,
    val value: LuaValueRange
)

internal data class LuaValueRange(
    val literal: LuaLiteral,
    val start: Int,
    val end: Int
)

internal data class LuaTableRange(
    val openStart: Int,
    val closeStart: Int,
    val closeEnd: Int,
    val entries: List<LuaTableEntry>
)

internal data class LuaTableEntry(
    val key: LuaValueRange?,
    val value: LuaValueRange,
    val separator: LuaSeparator?
)

internal data class LuaSeparator(val start: Int, val text: String)

internal sealed interface LuaLiteral {
    data class StringValue(val value: String) : LuaLiteral
    data class NumberValue(val raw: String) : LuaLiteral
    data class BooleanValue(val value: Boolean) : LuaLiteral
    data class TableValue(val range: LuaTableRange) : LuaLiteral

    data object Nil : LuaLiteral
    data object Computed : LuaLiteral
    data object BinaryString : LuaLiteral

    fun asInt(): Int? = when (this) {
        is StringValue -> value.toIntOrNull()
        is NumberValue -> if (raw.removePrefix("-").startsWith("0x", ignoreCase = true)) {
            val negative = raw.startsWith('-')
            val digits = raw.substring(if (negative) 3 else 2)
            (if (negative) "-$digits" else digits).toIntOrNull(16)
        } else {
            raw.toExactDecimalInt()
        }
        else -> null
    }
}

// Shift the decimal point using the spelling of the numeral. Floating-point
// conversion could round a fraction to an integer or underflow it to zero.
private fun String.toExactDecimalInt(): Int? {
    val negative = startsWith('-')
    val exponentStart = indexOf('e', ignoreCase = true).let { if (it < 0) length else it }
    val mantissa = substring(if (negative) 1 else 0, exponentStart)
    val dot = mantissa.indexOf('.')
    val fractionDigits = if (dot < 0) 0 else mantissa.length - dot - 1
    val digits = mantissa.replace(".", "").trimStart('0')
    if (digits.isEmpty()) return 0

    val exponent = if (exponentStart == length) 0 else substring(exponentStart + 1).toIntOrNull() ?: return null
    val significant = digits.trimEnd('0')
    val zeroes = exponent.toLong() - fractionDigits + (digits.length - significant.length)
    if (zeroes < 0 || significant.length + zeroes > 10) return null

    val magnitude = significant + "0".repeat(zeroes.toInt())
    return (if (negative) "-$magnitude" else magnitude).toIntOrNull()
}
