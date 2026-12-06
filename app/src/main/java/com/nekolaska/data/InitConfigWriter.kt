package com.nekolaska.data

import com.nekolaska.ktx.io.LuaConfig
import com.nekolaska.ktx.io.LuaLiteral
import com.nekolaska.ktx.io.LuaTableEntry
import com.nekolaska.ktx.io.LuaTableRange
import com.nekolaska.ktx.io.LuaValueRange

/** Rewrites only selected literal ranges and leaves surrounding Lua source intact. */
internal object InitConfigWriter {
    private data class Edit(val start: Int, val end: Int, val replacement: String)

    internal fun writeRanges(
        raw: String,
        syntax: LuaConfig,
        previous: ProjectInitValues,
        next: ProjectInitValues
    ): String {
        val edits = mutableListOf<Edit>()
        val missing = mutableListOf<String>()
        val newline = newlineOf(raw)

        for (field in InitField.entries) {
            if (field.readValue(previous) == field.readValue(next)) continue

            val active = field.active(syntax)
            val canonical = syntax.assignment(field.key)
            val alias = field.alias?.let(syntax::assignment)
            val neLuaJThemeAlias = (alias?.value?.literal as? LuaLiteral.StringValue)?.value
                ?.takeIf { field == InitField.THEME && it.startsWith("Theme_NeLuaJ_") }
            val assignment = when {
                field != InitField.THEME -> active ?: canonical ?: alias
                neLuaJThemeAlias != null && active == alias -> alias
                else -> canonical
            }

            if (assignment == null) {
                missing += "${field.key} = ${render(field, next)}"
            } else {
                editValue(edits, raw, assignment.value, field, next, newline)
            }
            if (alias != null && alias != assignment && neLuaJThemeAlias != null && neLuaJThemeAlias != next.theme) {
                editValue(edits, raw, alias.value, field, next, newline)
            }
        }

        if (missing.isNotEmpty()) {
            val table = syntax.returnedTable
            if (table == null) {
                val indent = syntax.assignments.firstOrNull()?.let { leadingIndent(raw, it.keyStart) }.orEmpty()
                val prefix = if (raw.isEmpty() || raw == "\uFEFF" || raw.last() in "\r\n") "" else newline
                val text = missing.joinToString(newline, prefix = prefix, postfix = newline) { indent + it }
                edits += Edit(raw.length, raw.length, text)
            } else {
                appendToTable(edits, raw, table, table.entries.lastOrNull(), missing, newline)
            }
        }

        return buildString {
            var cursor = 0
            for (edit in edits.sortedWith(compareBy<Edit> { it.start }.thenBy { it.end })) {
                check(edit.start >= cursor) { "Overlapping init.lua edits" }
                append(raw, cursor, edit.start)
                append(edit.replacement)
                cursor = edit.end
            }
            append(raw, cursor, raw.length)
        }
    }

    private fun editValue(
        edits: MutableList<Edit>,
        raw: String,
        value: LuaValueRange,
        field: InitField,
        config: ProjectInitValues,
        newline: String
    ) {
        when (val literal = value.literal) {
            is LuaLiteral.TableValue -> {
                editPermissions(edits, raw, literal.range, config.userPermission, newline)
                return
            }
            is LuaLiteral.NumberValue -> {
                // Keep any whitespace or comment between an old unary minus and its numeral.
                if (literal.raw.startsWith('-')) {
                    val digitsStart = value.end - (literal.raw.length - 1)
                    edits += Edit(value.start, value.start + 1, "")
                    edits += Edit(digitsStart, value.end, render(field, config, bareNumber = true))
                    return
                }
            }
            else -> Unit
        }
        val replacement = render(field, config, quoteAt(raw, value.start), value.literal is LuaLiteral.NumberValue)
        edits += Edit(value.start, value.end, replacement)
    }

    private fun render(field: InitField, config: ProjectInitValues, delimiter: Char = '"', bareNumber: Boolean = false): String {
        if (field == InitField.PERMISSIONS) {
            return if (config.userPermission.isEmpty()) "{}" else {
                config.userPermission.joinToString(", ", prefix = "{ ", postfix = " }") { quote(it) }
            }
        }
        return when (val value = field.readValue(config)) {
            is String -> quote(value, delimiter)
            is Int -> if (bareNumber) value.toString() else quote(value.toString(), delimiter)
            is Boolean -> value.toString()
            else -> error("Unsupported init.lua field: ${field.key}")
        }
    }

    private fun editPermissions(
        edits: MutableList<Edit>,
        raw: String,
        table: LuaTableRange,
        wanted: List<String>,
        newline: String
    ) {
        val desiredPositions = wanted.withIndex().associate { (index, permission) -> permission to index }
        val entries = table.entries
        var oldStart = 0
        var newStart = 0
        var lastKept: LuaTableEntry? = null

        fun editGap(oldEnd: Int, newEnd: Int, before: LuaTableEntry?) {
            val reused = minOf(oldEnd - oldStart, newEnd - newStart)
            for (offset in 0 until reused) {
                val entry = entries[oldStart + offset]
                val value = entry.value
                val replacement = quote(wanted[newStart + offset], quoteAt(raw, value.start))
                edits += Edit(value.start, value.end, replacement)
                lastKept = entry
            }
            for (index in oldStart + reused until oldEnd) {
                val entry = entries[index]
                edits += Edit(entry.value.start, entry.value.end, "")
                entry.separator?.let { edits += Edit(it.start, it.start + it.text.length, "") }
            }
            if (newStart + reused == newEnd) return

            val added = wanted.subList(newStart + reused, newEnd)
            val style = before?.value ?: lastKept?.value
            val delimiter = style?.let { quoteAt(raw, it.start) } ?: '"'
            val literals = added.map { quote(it, delimiter) }
            if (before == null) {
                appendToTable(edits, raw, table, lastKept, literals, newline)
            } else {
                val position = before.value.start
                val indent = ownLineIndent(raw, position, table.openStart)
                val gap = if (indent == null) " " else newline + indent
                val suffix = tableSeparator(table) + gap
                edits += Edit(position, position, literals.joinToString(suffix, postfix = suffix))
            }
        }

        // Keep existing spellings in the requested order where possible. Use the gaps for
        // renamed, removed, or added entries, without consuming comments or whitespace.
        for ((index, entry) in entries.withIndex()) {
            val spelling = (entry.value.literal as LuaLiteral.StringValue).value
            val desired = desiredPositions[InitConfigContract.normalizePermission(spelling) ?: spelling] ?: continue
            if (desired < newStart) continue
            editGap(index, desired, entry)
            lastKept = entry
            oldStart = index + 1
            newStart = desired + 1
        }
        editGap(entries.size, wanted.size, before = null)
    }

    private fun appendToTable(
        edits: MutableList<Edit>,
        raw: String,
        table: LuaTableRange,
        last: LuaTableEntry?,
        fields: List<String>,
        newline: String
    ) {
        val separator = tableSeparator(table)
        val trailing = if (last?.separator != null) separator else ""
        if (last != null && last.separator == null) {
            edits += Edit(last.value.end, last.value.end, separator)
        }

        val closeIndent = ownLineIndent(raw, table.closeStart, table.openStart)
        if (closeIndent == null) {
            val prefix = if (raw[table.closeStart - 1].isWhitespace()) "" else " "
            val text = fields.joinToString("$separator ", prefix = prefix, postfix = "$trailing ")
            edits += Edit(table.closeStart, table.closeStart, text)
        } else {
            val first = table.entries.firstOrNull()
            val indent = first?.let { ownLineIndent(raw, (it.key ?: it.value).start, table.openStart) }
                ?: closeIndent + "  "
            val position = table.closeStart - closeIndent.length
            val text = fields.joinToString("$separator$newline", postfix = trailing + newline) { indent + it }
            edits += Edit(position, position, text)
        }
    }

    private fun tableSeparator(table: LuaTableRange): String =
        table.entries.lastOrNull { it.separator != null }?.separator?.text ?: ","

    private fun quoteAt(raw: String, position: Int): Char = if (raw[position] == '\'') '\'' else '"'

    private fun ownLineIndent(raw: String, position: Int, after: Int): String? {
        val start = lineStart(raw, position)
        if (start <= after) return null
        return raw.substring(start, position).takeIf { prefix -> prefix.all { it == ' ' || it == '\t' } }
    }

    private fun leadingIndent(raw: String, position: Int): String =
        raw.substring(lineStart(raw, position), position).removePrefix("\uFEFF").takeWhile { it == ' ' || it == '\t' }

    private fun lineStart(raw: String, position: Int): Int = raw.lastIndexOfAny(charArrayOf('\r', '\n'), position - 1) + 1

    private fun newlineOf(raw: String): String {
        val first = raw.indexOfAny(charArrayOf('\r', '\n'))
        if (first < 0) return "\n"
        val char = raw[first]
        val next = raw.getOrNull(first + 1)
        return if ((next == '\r' || next == '\n') && next != char) "$char$next" else char.toString()
    }

    private fun quote(value: String, delimiter: Char = '"'): String = buildString {
        append(delimiter)
        for (char in value) {
            when (char) {
                delimiter, '\\' -> append('\\').append(char)
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                in '\u0000'..'\u001f', '\u007f' -> append('\\').append(char.code.toString().padStart(3, '0'))
                else -> append(char)
            }
        }
        append(delimiter)
    }
}
