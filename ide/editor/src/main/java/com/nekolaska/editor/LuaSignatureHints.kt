package com.nekolaska.editor

import com.nekolaska.layout.LayoutSource.Token
import com.nekolaska.editor.JavaCatalog.Member
import com.nekolaska.editor.LuaValueSyntax.Expr

/** Rank, never discard, plausible overloads. Lua conversions and runtime
 * dispatch can still select another signature. Only finished slots count. */
internal class LuaSignatureHints(
    private val tokens: List<Token>, private val scopes: LuaScopes, private val receiver: LuaJavaReceiver,
    open: Int, last: Int, private val skip: Int
) {

    // If the active argument is still empty the AST cannot supply a full
    // argument list. Preserve its position using only same-depth commas.
    private val slots = buildList {
        val args = scopes.syntax.call(open)?.arguments
        if (args != null) {
            for (arg in args.dropLast(1)) if (arg.stop <= last) add(arg)
        } else {
            var first = open + 1
            for (i in first..last) {
                if (tokens[i].text != "," || scopes.depthAt(i) != scopes.depthAt(open) + 1) continue
                add(Expr(first, i))
                first = i + 1
            }
        }
    }
    val active = slots.size + 1 - skip

    fun rank(entries: List<Member>): List<Member> {
        if (entries.size < 2 || slots.size <= skip) return entries
        return receiver.calls.rank(entries, slots.drop(skip))
    }
}
