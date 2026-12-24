package com.nekolaska.compiler

import com.nekolaska.language.ApplicationGraph
import java.util.function.Function

/** Advisory only. Keep facts, not syntax trees or emitted code, between observations.
 * Scores are structural priorities, not execution counts or a prediction of latency. */
class ShadowPlanner(
    private val graph: ApplicationGraph,
    private val maxModules: Int,
    private val maxBytes: Int,
    private val rejection: Function<CompilerInput.Locals, String?>
) {
    enum class Target { MODULE, GROUP, FUNCTIONS, VM }

    data class Advice(val target: Target, val reason: String, val groupCandidates: Int) {
        val summary: String get() = target.name + " · " + reason +
            if (groupCandidates == 0) "" else " · 命名调用组线索 $groupCandidates（仅静态分析）"
    }

    private data class Facts(
        val bytes: Int, val dependencies: Set<String>, val blocked: String?,
        val loops: Int, val groups: Int, val groupSize: Int, val leaves: Int, val loopCalls: Int
    )

    private val facts = sortedMapOf<String, Facts>()

    fun observe(path: String, input: CompilerInput.Locals, sourceBytes: Int) {
        require(sourceBytes >= 0 && path in graph.modules.values && path !in facts)
        val blocked = if (path == graph.modules["main"]) "入口保留 VM" else rejection.apply(input)
        val summary = CallSummary.summarize(input)
        val calls = summary?.entries.orEmpty()
        val groups = calls.values.count { caller ->
            !caller.rebound && caller.unknownCalls == 0 && caller.targets.isNotEmpty() &&
                caller.targets.all { it != caller.symbol && calls[it]?.rebound == false }
        }
        // Consult the actual partitioner, including its owner restrictions and leaf count cap.
        // Never infer permission to emit from call-site counts or a proposed group.
        val group = if (calls.isEmpty()) null else FunctionPartition.preferredGroup(path, input, rejection, calls)
        val split = if (calls.isEmpty() || group != null) null else FunctionPartition.plan(path, input, rejection)
        var used = 0
        var loopCalls = 0
        if (split != null) for ((i, stmt) in split.vm.body.withIndex()) {
            if (stmt === input.body[i] || stmt !is Statement.Declare) continue
            val entry = calls[stmt.symbols.singleOrNull() ?: continue] ?: continue
            // Crossing VM/Class per call is rarely worthwhile for a tiny one-op helper.
            if (entry.rebound || entry.nodes < 8 || entry.loopCalls == 0) continue
            used++
            loopCalls += entry.loopCalls
        }
        val dependencies = input.metadata.imports.mapTo(sortedSetOf()) { graph.modules[it] ?: "" }
        facts[path] = Facts(sourceBytes, dependencies, blocked, summary?.loops ?: 0, groups,
            group?.count ?: 0, used, loopCalls)
    }

    fun plan(): Map<String, Advice> {
        // Resolve complete module closures first. A VM companion never satisfies require.
        // Cycles, missing observations and rejected dependencies stay unresolved.
        val closures = mutableMapOf<String, Set<String>>()
        do {
            val before = closures.size
            for ((path, item) in facts) {
                if (path in closures || item.blocked != null || !closures.keys.containsAll(item.dependencies)) continue
                val closure = linkedSetOf(path)
                for (dep in item.dependencies) closure.addAll(closures.getValue(dep))
                closures[path] = closure
            }
        } while (closures.size > before)

        val result = mutableMapOf<String, Advice>()
        var remaining = maxBytes
        // A loop and its dependencies take precedence over isolated tiny helpers.
        // Break ties by total source cost then stable path, independent of discovery order.
        val order = closures.keys.filter { facts.getValue(it).loops > 0 }
            .sortedWith(compareByDescending<String> { facts.getValue(it).loops }
            .thenBy { path -> closures.getValue(path).sumOf { facts.getValue(it).bytes } }
            .thenBy { it })
        for (path in order) {
            val added = closures.getValue(path) - result.keys
            if (added.isEmpty() || result.size + added.size > maxModules) continue
            val cost = added.sumOf { facts.getValue(it).bytes }
            if (cost > remaining) continue
            for (member in added) {
                val f = facts.getValue(member)
                val reason = when {
                    member != path -> "依赖 · $path"
                    f.loops > 0 -> "整模块 · 循环 ${f.loops}"
                    else -> "整模块"
                }
                result[member] = Advice(Target.MODULE, reason, f.groups)
            }
            remaining -= cost
        }
        val helpers = facts.keys.sortedWith(compareByDescending<String> { facts.getValue(it).groupSize > 0 }
            .thenByDescending { facts.getValue(it).loopCalls }
            .thenByDescending { facts.getValue(it).leaves }.thenBy { facts.getValue(it).bytes }.thenBy { it })
        var slots = maxModules - result.size
        for (path in helpers) {
            if (path in result) continue
            val f = facts.getValue(path)
            val fits = slots > 0 && f.bytes <= remaining
            if ((f.groupSize > 0 || f.leaves > 0) && fits) {
                result[path] = if (f.groupSize > 0)
                    Advice(Target.GROUP, "通过分组策略 · ${f.groupSize} 个函数", f.groups)
                else Advice(Target.FUNCTIONS, "可用叶函数 ${f.leaves} · 循环调用点 ${f.loopCalls}", f.groups)
                remaining -= f.bytes
                slots--
            } else {
                val reason = when {
                    path in closures && f.loops > 0 || f.groupSize > 0 || f.leaves > 0 -> "模块或依赖闭包超出预算"
                    path in closures -> "未见循环收益"
                    else -> f.blocked ?: "依赖未通过或存在循环"
                }
                result[path] = Advice(Target.VM, reason, f.groups)
            }
        }
        return result.toSortedMap()
    }
}
