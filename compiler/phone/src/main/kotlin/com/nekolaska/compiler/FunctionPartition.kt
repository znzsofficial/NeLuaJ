package com.nekolaska.compiler

import java.util.function.Function

/** Unconditional top-level functions only. Bindings stay at their original VM sites. */
class FunctionPartition private constructor(
    val vm: CompilerInput.Locals, val companionInput: CompilerInput.Locals, val count: Int
) {
    companion object {
        private class Binding(val index: Int, val symbol: Int?, val fn: Value.Lambda)

        private fun binding(index: Int, stmt: Statement): Binding? {
            val candidate = when (stmt) {
                is Statement.LocalFunction -> Binding(index, stmt.symbol,
                    Value.Lambda(stmt.parameters, stmt.captures, stmt.body, stmt.span, stmt.async, stmt.variadic))
                is Statement.Declare -> Binding(index, stmt.symbols.singleOrNull() ?: return null,
                    stmt.initializers.singleOrNull() as? Value.Lambda ?: return null)
                is Statement.Exit -> Binding(index, null, stmt.values.singleOrNull() as? Value.Lambda ?: return null)
                else -> return null
            }
            return candidate.takeUnless { it.fn.async || it.fn.variadic != null }
        }

        private fun lookup(path: String, position: Int, span: Span): Value.IndexRead {
            val slot = Value.Constant(position.toString(), ValueKind.INTEGER, span)
            return Value.IndexRead(Value.Host("__nl_aot:$path", span), slot, span)
        }

        private const val MAX_FUNCTIONS = 16

        /** Only a call *inside* a numeric loop justifies preferring a group to
         * isolated leaves. Keep explicit group and leaf probes independent. */
        @JvmStatic fun planAuto(path: String, input: CompilerInput.Locals,
                                rejection: Function<CompilerInput.Locals, String?>): FunctionPartition? {
            if (input.body.indices.any { binding(it, input.body[it])?.fn?.captures?.isNotEmpty() == true }) {
                val calls = CallSummary.analyze(input)
                preferredGroup(path, input, rejection, calls)?.let { return it }
            }
            return plan(path, input, rejection)
        }

        internal fun preferredGroup(path: String, input: CompilerInput.Locals,
                                    rejection: Function<CompilerInput.Locals, String?>,
                                    calls: Map<Int, CallSummary.Entry>): FunctionPartition? =
            group(path, input, rejection, calls, requireLoop = true)

        @JvmStatic fun planGroup(path: String, input: CompilerInput.Locals,
                                 rejection: Function<CompilerInput.Locals, String?>): FunctionPartition? =
            group(path, input, rejection, CallSummary.analyze(input), requireLoop = false)

        /** Only earlier, immutable bindings can enter a closure. Building in
         * declaration order excludes recursion, forward edges and alias guessing.
         * A shared dependency appears once even if several paths reach it. */
        private fun group(path: String, input: CompilerInput.Locals,
                          rejection: Function<CompilerInput.Locals, String?>,
                          summary: Map<Int, CallSummary.Entry>, requireLoop: Boolean): FunctionPartition? {
            if (summary.isEmpty()) return null
            val closures = mutableMapOf<Int, List<Binding>>()
            var best: List<Binding>? = null
            var bestCalls = if (requireLoop) 1 else 0
            for ((index, stmt) in input.body.withIndex()) {
                val candidate = binding(index, stmt) ?: continue
                val symbol = candidate.symbol
                if (symbol != null && summary[symbol]?.rebound != false) continue
                val fn = candidate.fn
                if (fn.captures.isEmpty()) {
                    if (symbol != null && LeafShape.of(fn.parameters, fn.body) != null)
                        closures[symbol] = listOf(candidate)
                    continue
                }
                if (fn.captures.size >= MAX_FUNCTIONS || !fn.captures.all { it in closures }) continue
                val proof = GroupBody(fn.captures.toSet())
                if (!proof.accepts(fn.body)) continue
                val dependencies = fn.captures.flatMapTo(mutableSetOf()) { closures.getValue(it) }
                if (dependencies.size >= MAX_FUNCTIONS) continue
                val members = dependencies.sortedBy { it.index } + candidate
                if (symbol != null) closures[symbol] = members
                if (proof.loopCalls < bestCalls) continue
                if (requireLoop && symbol != null && summary.getValue(symbol).let { !it.escapes && it.calls == 0 }) continue
                if (proof.loopCalls == bestCalls && best != null && members.size >= best.size) continue
                bestCalls = proof.loopCalls
                best = members
            }
            val group = best ?: return null
            val statements = input.body.toMutableList()
            val declarations = mutableListOf<Statement>()
            val fields = group.mapIndexed { ordinal, member ->
                val span = input.body[member.index].span
                val replacement = lookup(path, ordinal + 1, span)
                val id = member.symbol
                statements[member.index] = if (id == null) Statement.Exit(listOf(replacement), span)
                    else Statement.Declare(listOf(id), listOf(replacement), span)
                val exported = if (id == null) member.fn else {
                    declarations.add(input.body[member.index])
                    Value.Read(id, span)
                }
                Value.Entry(null, null, exported)
            }
            val span = Span(fields.first().value.span.start, fields.last().value.span.end)
            declarations.add(Statement.Exit(listOf(Value.TableValue(fields, span)), span))
            val generated = input.withBody(declarations)
            if (rejection.apply(generated) != null) return null
            return FunctionPartition(input.withBody(statements), generated, group.size)
        }

        @JvmStatic fun plan(path: String, input: CompilerInput.Locals,
                            rejection: Function<CompilerInput.Locals, String?>): FunctionPartition? {
            val fields = mutableListOf<Value.Entry>()
            val statements = input.body.toMutableList()
            for ((index, stmt) in input.body.withIndex()) {
                if (fields.size == MAX_FUNCTIONS) break
                val candidate = binding(index, stmt) ?: continue
                val symbol = candidate.symbol ?: continue
                val fn = candidate.fn
                if (fn.captures.isNotEmpty() ||
                    LeafShape.of(fn.parameters, fn.body) == null) continue
                fields.add(Value.Entry(null, null, fn))
                val span = stmt.span
                statements[index] = Statement.Declare(listOf(symbol), listOf(lookup(path, fields.size, span)), span)
            }
            if (fields.isEmpty()) return null
            val span = Span(fields.first().value.span.start, fields.last().value.span.end)
            val exports = Statement.Exit(listOf(Value.TableValue(fields, span)), span)
            val generated = input.withBody(listOf(exports))
            // Reuse the host's policy on the exact generated tree. In particular,
            // owner pages cannot move arithmetic capable of triggering metamethods.
            if (rejection.apply(generated) != null) return null
            return FunctionPartition(input.withBody(statements), generated, fields.size)
        }
    }
}
