package com.nekolaska.editor

import com.nekolaska.compiler.*
import com.nekolaska.language.LuaLexer
import com.nekolaska.language.ModernLua

/** Pure source transformation. Successful lowering produces text for the compatibility compiler.
 * Never infer a dialect by retrying a rejected chunk with another grammar. */
object LuaLocalLowering {
    enum class Dialect { STANDARD, LOCAL_PLUS, APPLICATION }
    enum class Status { OK, REJECTED, UNSUPPORTED, LIMIT }

    class Result internal constructor(
        val status: Status, val code: String? = null,
        private val offsets: IntArray? = null,
        /** Original UTF-16 source position, when the frontend has a reliable anchor. */
        val issue: ModernLua.Issue? = null
    ) {
        private val lines = if (code == null) 0 else 1 + NEWLINE.findAll(code).count()

        fun originalOffset(generatedOffset: Int): Int? {
            if (code == null || generatedOffset !in 0..code.length) return null
            return (offsets?.get(generatedOffset) ?: generatedOffset).takeIf { it >= 0 }
        }
        // Substitutions never add or remove line breaks. Do not invent a column.
        fun originalLine(generatedLine: Int) = generatedLine.takeIf { it in 1..lines }
    }

    fun identity(source: String) = Result(Status.OK, source)

    private val NEWLINE = Regex("\r\n|\n\r|\r|\n")

    // Preserve the host experiment's single-argument JVM method.
    fun lower(source: String) = lower(source, Dialect.LOCAL_PLUS)

    fun lower(source: String, dialect: Dialect): Result = lower(source, dialect, null)

    fun lower(source: String, dialect: Dialect, analyzed: ModernLua.Result?): Result {
        val prepared = Preparation.prepare(source, dialect, analyzed)
        return prepared.input?.let(::render) ?: Result(prepared.status, issue = prepared.issue)
    }

    /** Bind only. No compatibility text or generated source map is materialized.
     * A supplied analysis must belong to this exact source snapshot. */
    fun check(source: String, dialect: Dialect, analyzed: ModernLua.Result? = null): Result {
        val prepared = Preparation.prepare(source, dialect, analyzed)
        return Result(prepared.status, issue = prepared.issue)
    }

    @JvmStatic
    @JvmName("render")
    fun render(input: CompilerInput): Result {
        val source = input.source
        if (input is CompilerInput.Standard) return Result(Status.OK, source)
        input as CompilerInput.Locals
        val lowered = expand(source, input.metadata)
        val intermediate = lowered.code ?: return lowered
        if (!input.modern) return lowered
        // Compound writes and jumps can change token positions before this pass.
        val emitted = ModernLua.analyze(intermediate)
        emitted.issues.firstOrNull()?.let { issue ->
            val original = lowered.originalOffset(issue.offset)
            val status = when (emitted.inputFailure) {
                ModernLua.InputFailure.LIMIT -> Status.LIMIT
                ModernLua.InputFailure.UNSUPPORTED -> Status.UNSUPPORTED
                null -> Status.REJECTED
            }
            return Result(status, issue = original?.let { issue.copy(offset = it) })
        }
        val expansion = emitted.expand()
        val code = expansion.code ?: return Result(Status.LIMIT)
        val offsets = IntArray(code.length + 1) { index ->
            expansion.originalOffset(index)?.let(lowered::originalOffset) ?: -1
        }
        return Result(Status.OK, code, offsets)
    }

    // Replacements address the original source. Insertions at the same offset are stable:
    // the surrounding loop opens before a statement, and a nested RHS closes before return.
    private data class Patch(val from: Int, val to: Int, val text: String, val origin: Int? = null)

    private fun expand(source: String, metadata: ProgramMetadata): Result {
        if (metadata.edits.isEmpty() && metadata.jumps.isEmpty()) return Result(Status.OK, source)
        val patches = mutableListOf<Patch>()
        fun insert(at: Int, text: String) { patches.add(Patch(at, at, text)) }
        fun replace(span: Span, text: String) { patches.add(Patch(span.start, span.end, text)) }

        // Choose a prefix outside the source identifier set, even for captures and nested updates.
        val names = Regex("[A-Za-z_][A-Za-z_0-9]*").findAll(source).map { it.value }.toHashSet()
        var id = 0
        fun fresh(): String {
            var name: String
            do { name = "__nl" + id++ } while (name in names)
            return name
        }
        for (loop in metadata.jumps) {
            val label = fresh()
            if (!loop.repeat) insert(loop.start, "do ")
            else loop.terminal?.let { insert(it.start, "do ") }
            for (site in loop.sites) replace(site, "goto $label ")
            insert(loop.end, if (loop.repeat) " ::$label:: " else " end ::$label:: ")
        }
        for (edit in metadata.edits) {
            val op = edit.operator
            val operation = source.substring(op.start, op.end - 1)
            val separator = edit.separator
            if (separator == null) {
                insert(op.start, "= ")
                val name = source.substring(edit.target.start, edit.target.end)
                patches.add(Patch(op.start, op.start, name, edit.target.start))
                replace(op, " $operation")
            } else {
                val receiver = fresh()
                insert(edit.target.start, "do local $receiver = (")
                val dest = if (edit.close != null) {
                    val key = fresh()
                    replace(separator, "); local $key = (")
                    replace(edit.close, "); $receiver[$key]")
                    "$receiver[$key]"
                } else {
                    replace(separator, "); $receiver.")
                    "$receiver.${edit.field}"
                }
                replace(op, "= $dest $operation")
            }
            insert(edit.rhs.start, "(")
            insert(edit.rhs.end, if (separator == null) ")" else ") end ")
        }
        for (loop in metadata.jumps) if (loop.repeat) loop.terminal?.let { insert(it.end, " end ") }

        val size = source.length + patches.sumOf { it.text.length - (it.to - it.from) }
        if (size > LuaLexer.MAX_BYTES) return Result(Status.LIMIT)
        val output = StringBuilder(size)
        val offsets = IntArray(size + 1)
        var cursor = 0
        fun copyTo(stop: Int) {
            while (cursor < stop) {
                offsets[output.length] = cursor
                output.append(source[cursor++])
            }
        }
        for (patch in patches.sortedBy { it.from }) {
            if (patch.from < cursor) return Result(Status.REJECTED)
            copyTo(patch.from)
            for (i in patch.text.indices)
                offsets[output.length + i] = patch.origin?.plus(i) ?: patch.from
            output.append(patch.text)
            cursor = patch.to
        }
        copyTo(source.length)
        offsets[output.length] = source.length
        val code = output.toString()
        if (code.toByteArray().size > LuaLexer.MAX_BYTES) return Result(Status.LIMIT)
        return Result(Status.OK, code, offsets)
    }
}
