package com.nekolaska.editor

import com.nekolaska.layout.LayoutSource.Token

/** A single query. The index is read-only after construction, while flow,
 * fragment parsing and their work limits belong to this caller alone. */
internal class LuaScopes private constructor(
    tokens: List<Token>, completion: Boolean, onName: ((Int, Int, Boolean) -> Unit)?
) {
    @JvmOverloads constructor(tokens: List<Token>, onName: ((Int, Int, Boolean) -> Unit)? = null) :
        this(tokens, false, onName)

    constructor(tokens: List<Token>, completion: Boolean) : this(tokens, completion, null)

    // A lexical visitor must see its own callbacks, including for corpus parity checks.
    val index = if (tokens is LuaBufferTokens && onName == null) tokens.session.scopeIndex
        else LuaScopeIndex(tokens, onName)

    val flow by lazy(LazyThreadSafetyMode.NONE) { LuaFunctionFlow(tokens, this) }
    val syntax by lazy(LazyThreadSafetyMode.NONE) { LuaValueSyntax(tokens, this, completion) }

    data class Assignment(val target: Int, val paths: List<LuaValueSyntax.Expr>)
    fun reachingAssignment(use: Int) = index.reachingAssignment(use, syntax)
    fun depthAt(i: Int) = index.depthAt(i)
    fun moduleReturn() = index.moduleReturn()
    fun sameLevel(id: Int, use: Int) = index.sameLevel(id, use)
    fun directStatement(id: Int, at: Int) = index.directStatement(id, at)
    fun field(i: Int) = index.field(i)
    fun functionEnd(i: Int) = index.functionEnd(i)
    fun lambdaEnd(i: Int) = index.lambdaEnd(i)
    fun declaration(i: Int) = index.declaration(i)
    fun possibleReceiver(i: Int) = index.possibleReceiver(i)
    fun stable(i: Int) = index.stable(i)
    fun valueEnd(i: Int) = index.valueEnd(i)
    fun binding(i: Int) = index.binding(i)
    fun globalRequire(i: Int) = index.globalRequire(i)
    fun possibleAssignmentComma(i: Int) = index.possibleAssignmentComma(i)
    fun questionStatement(i: Int) = index.questionStatement(i)
    fun conditionalImport(i: Int) = index.conditionalImport(i)
    fun assignmentAt(i: Int) = index.assignmentAt(i)
}
