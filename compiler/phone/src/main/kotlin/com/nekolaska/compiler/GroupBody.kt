package com.nekolaska.compiler

/** A group may call only earlier proven synchronous functions by their bound symbols.
 * Unknown higher-order values and nested closures stay on the VM. This is a
 * call-boundary proof; the ordinary Class policy still checks every operation. */
internal class GroupBody(private val bindings: Set<Int>) {
    private var called = false
    private var inLoop = false
    var loopCalls = 0
        private set

    fun accepts(body: List<Statement>) = body.all(::statement) && called

    private fun statement(stmt: Statement): Boolean = when (stmt) {
        is Statement.Declare -> stmt.initializers.all(::expression)
        is Statement.Store -> stmt.symbol !in bindings && expression(stmt.value)
        is Statement.AssignList -> stmt.targets.all { it is Destination.Slot && it.symbol !in bindings } &&
            stmt.values.all(::expression)
        is Statement.Exit -> stmt.values.all(::expression)
        is Statement.Choose -> stmt.arms.all { arm ->
            (arm.test?.let(::expression) != false) && arm.body.all(::statement)
        }
        is Statement.For -> stmt.numeric && stmt.inputs.all(::expression) && repeated(stmt.body)
        is Statement.Scope -> stmt.body.all(::statement)
        else -> false
    }

    private fun repeated(body: List<Statement>): Boolean {
        val previous = inLoop
        inLoop = true
        val accepted = body.all(::statement)
        inLoop = previous
        return accepted
    }

    private fun expression(v: Value): Boolean = when (v) {
        is Value.Constant, is Value.Read -> true
        is Value.Binary -> expression(v.left) && expression(v.right)
        is Value.Negate -> expression(v.operand)
        is Value.Not -> expression(v.operand)
        is Value.Apply -> {
            called = true
            if (inLoop) loopCalls++
            (v.callee as? Value.Read)?.let { it.symbol in bindings } == true && v.arguments.all(::expression)
        }
        else -> false
    }
}
