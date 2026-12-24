package com.nekolaska.compiler

import com.nekolaska.editor.LuaLocalLowering.Dialect
import org.junit.Assert.*
import org.junit.Test

class FlowGraphTest {
    private fun lower(source: String): FlowGraph {
        val unit = Preparation.prepare(source, Dialect.APPLICATION).input as CompilerInput.Locals
        val graph = FlowGraph.lower(unit.body)
        val targets = graph.ops.mapNotNull {
            when (it) {
                is FlowOp.Go -> it.target
                is FlowOp.TestFalse -> it.target
                is FlowOp.ForStart -> it.target
                is FlowOp.ForNext -> it.target
                else -> null
            }
        }
        assertTrue(targets.all { it in 0..graph.ops.size })
        assertEquals(targets.toSet(), graph.targets)
        return graph
    }

    @Test fun loopEdgesResolveWithinOneFunctionAndKeepRepeatLocals() {
        val graph = lower("""
            for i=1,5 do
                repeat
                    local x=i
                    if x==2 then continue end
                    if x==3 then break end
                until x>0
                if i==4 then continue end
                break
            end
        """.trimIndent())
        val ops = graph.ops
        val start = ops.filterIsInstance<FlowOp.ForStart>().single()
        val next = ops.filterIsInstance<FlowOp.ForNext>().single()
        assertSame(start.loop, (ops[next.target] as FlowOp.Enter).iteration)
        assertSame(start.loop, (ops[start.target] as FlowOp.ForEnd).loop)
        val jumps = ops.filterIsInstance<FlowOp.Go>()
        val condition = jumps[0].target
        assertTrue(ops[condition] is FlowOp.TestFalse)
        assertTrue(ops[condition + 1] is FlowOp.Leave)
        assertEquals(condition + 2, jumps[1].target)
        assertSame(next, ops[jumps[2].target])
        assertEquals(start.target, jumps[3].target)
    }

    @Test fun functionBodiesHavePrivateTargetsAndDeadCodeIsRetained() {
        val graph = lower("local function f() while true do break end end if false then f() end")
        val fn = (graph.ops.first() as FlowOp.Exec).statement as Statement.LocalFunction
        assertEquals(1, graph.ops.filterIsInstance<FlowOp.Exec>().count { it.statement is Statement.Effect })
        assertEquals(setOf(graph.ops.size), graph.targets)
        val child = FlowGraph.lower(fn.body)
        assertEquals(setOf(0, child.ops.size), child.targets)
        assertThrows(IllegalArgumentException::class.java) {
            FlowGraph.lower(listOf(Statement.Jump(0, true, Span(1, 2))))
        }
    }
}
