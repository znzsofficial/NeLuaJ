package com.nekolaska.ide

import androidx.lifecycle.lifecycleScope
import com.nekolaska.editor.AndroidApiIndex
import com.nekolaska.editor.LuaBufferTokens
import com.nekolaska.ideprobe.SymbolHelpPopup
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun EditorActivity.showSymbolHelp() {
    if (!ready()) return
    if (pane.hasComposingText()) return note("请先完成输入")
    val start = pane.selectionStart
    val end = pane.selectionEnd
    val term = AndroidApiIndex.term(pane.text, start, end)
    val id = revision
    val text = if (start == end && pane.text.length <= LuaBufferTokens.MAX_UNITS) pane.text.toString() else null
    lifecycleScope.launch {
        val help = try {
            text?.let { symbolHelpAt(it, start) } ?: withContext(Dispatchers.IO) {
                SymbolHelp.reference(term, readHelpBook())
            }
        }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (problem: Exception) {
            if (current(id)) note(problem.summary())
            return@launch
        }
        if (!current(id) || !ready() || pane.selectionStart != start || pane.selectionEnd != end) return@launch
        SymbolHelpPopup(this@showSymbolHelp, help).show()
    }
}
