package com.nekolaska.editor

import com.nekolaska.language.LuaToken as Token
import com.nekolaska.editor.LuaAst.*

/** Lexical identities only. A write can change the value without changing the
 * declaration. No field names, labels or implicit imports become editable names. */
class LuaAstBindings private constructor(
    private val tokens: List<Token>,
    private val onName: (Int, Int, Boolean) -> Unit,
    private val inspectUse: Int = -1,
    private val inspect: ((Frame) -> Unit)? = null,
    private val onImplicitShadow: ((Int) -> Unit)? = null
) {
    companion object {
        fun visit(tokens: List<Token>, tree: Block, onName: (Int, Int, Boolean) -> Unit) {
            LuaAstBindings(tokens, onName).block(tree)
        }

        /** Collect at a reference, never at a declaration, field key or literal.
         * The binder already owns initializer order, captures and branch boundaries. */
        fun visibleAt(tokens: List<Token>, tree: Block, use: Int, prefix: String,
                      onName: (Int, Int, Boolean) -> Unit = { _, _, _ -> }): Map<String, Int> {
            val result = linkedMapOf<String, Int>()
            val visitor = LuaAstBindings(tokens, onName, use, inspect = { start ->
                var frame: Frame? = start
                while (frame != null && result.size < 128) {
                    for ((name, id) in frame.locals) {
                        if (id < use && name.length > prefix.length && name.startsWith(prefix))
                            result.putIfAbsent(name, id)
                        if (result.size == 128) break
                    }
                    frame = frame.parent
                }
            })
            visitor.block(tree)
            return result
        }

        internal fun implicitAsyncConflict(tokens: List<Token>, tree: Block): Int? {
            var conflict: Int? = null
            LuaAstBindings(tokens, { _, _, _ -> }) { if (conflict == null) conflict = it }.block(tree)
            return conflict
        }
    }

    private class Frame(val parent: Frame?, val functionDepth: Int) {
        val locals = mutableMapOf<String, Int>()
    }

    private var current = Frame(null, 0)

    private inline fun scoped(function: Boolean = false, body: () -> Unit) {
        val parent = current
        current = Frame(parent, parent.functionDepth + if (function) 1 else 0)
        body()
        current = parent
    }

    private fun declare(name: Name) {
        current.locals[tokens[name.start].text] = name.start
        onName(name.start, name.start, false)
    }

    private fun reference(name: Name) {
        if (name.start == inspectUse) inspect?.invoke(current)
        val word = tokens[name.start].text
        var frame: Frame? = current
        var environment = word == "_ENV"
        while (frame != null) {
            val id = frame.locals[word]
            if (id != null) {
                onName(name.start, id, frame.functionDepth != current.functionDepth)
                return
            }
            if ("_ENV" in frame.locals) environment = true
            frame = frame.parent
        }
        if (!environment) onName(name.start, -1, false)
    }

    private fun block(body: Block) = body.statements.forEach(::statement)

    private fun statement(node: Stmt) {
        when (node) {
            is Local -> {
                // All RHS expressions see the old bindings, including closures.
                node.values.forEach(::expression)
                node.names.forEach(::declare)
            }
            is FunctionDecl -> {
                if (onImplicitShadow != null && node.local && node.function.async && tokens[node.start].text == "async") {
                    val name = tokens[node.target.start].text
                    if (name in current.locals) onImplicitShadow.invoke(node.target.start)
                }
                if (node.local) declare(node.target as Name) else expression(node.target)
                val method = node.target as? Member
                function(node.function, method?.takeIf { it.method }?.stop)
            }
            is Assign -> {
                node.targets.forEach(::expression)
                node.values.forEach(::expression)
            }
            is Invoke -> expression(node.call)
            is Return -> node.values.forEach(::expression)
            is Do -> scoped { block(node.body) }
            is If -> for (branch in node.branches) {
                branch.test?.let(::expression)
                // LuaJ++ puts the second statement of ?... in the outer block.
                if (branch.test == null && tokens[node.start].text == "?") block(branch.body)
                else scoped { block(branch.body) }
            }
            is Loop -> if (tokens[node.start].text == "repeat") {
                scoped {
                    block(node.body)
                    node.inputs.forEach(::expression)
                }
            } else {
                node.inputs.forEach(::expression)
                scoped {
                    node.variables.forEach(::declare)
                    block(node.body)
                }
            }
            is Selection -> selection(node)
            is Try -> {
                scoped { block(node.body) }
                node.handler?.let { handler ->
                    scoped {
                        node.error?.let(::declare)
                        block(handler)
                    }
                }
                node.cleanup?.let { cleanup -> scoped { block(cleanup) } }
            }
            is Import -> if (node.alias != null) declare(node.alias) else {
                for (path in node.paths) {
                    val literal = tokens[path.start].literal as? String ?: error("Unknown import")
                    val key = literal.substringAfterLast('.')
                    if (key != "*") current.locals[key] = path.start
                }
            }
            is Defer -> statement(node.action)
            is Transfer -> Unit
            is LuaAst.Error -> error("Recovered statements cannot prove bindings")
        }
    }

    private fun selection(node: Selection) {
        expression(node.selector)
        for (arm in node.cases) {
            arm.labels.forEach(::expression)
            scoped { block(arm.body) }
        }
    }

    private fun function(node: FunctionExpr, implicitSelf: Int? = null) {
        scoped(function = true) {
            // Match LuaScopes' synthetic receiver identity at the opening '('.
            if (implicitSelf != null) current.locals["self"] = implicitSelf
            node.parameters.forEach(::declare)
            // ModernLua rejects default references to the same or later parameters by identity.
            node.defaults.values.forEach(::expression)
            block(node.body)
        }
    }

    private fun expression(node: Expr) {
        when (node) {
            is Name -> reference(node)
            is Interpolated -> node.holes.forEach(::expression)
            is Literal -> Unit
            is Member -> expression(node.base)
            is Index -> {
                expression(node.base)
                expression(node.key)
            }
            is Call -> {
                if (!node.prefixAwait) expression(node.callee)
                node.arguments.forEach(::expression)
            }
            is Group -> expression(node.value)
            is Unary -> expression(node.operand)
            is Binary -> {
                expression(node.left)
                expression(node.right)
            }
            is FunctionExpr -> function(node)
            is Table -> for (field in node.fields) {
                if (field.computed) field.key?.let(::expression)
                expression(field.value)
            }
            is Conditional -> {
                expression(node.test)
                node.yes.forEach(::expression)
                node.no.forEach(::expression)
            }
            is Selection -> selection(node)
        }
    }
}
