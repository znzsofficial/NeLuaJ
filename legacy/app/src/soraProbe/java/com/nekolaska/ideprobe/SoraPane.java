package com.nekolaska.ideprobe;

import android.content.Context;
import com.androlua.MinimapViewport;
import com.nekolaska.editor.LegacyDiagnostics;
import com.nekolaska.editor.LuaVocabulary;
import java.util.AbstractList;
import org.luaj.LuaTable;

/** LuaJ++ controller adapter. Only this subclass knows about Lua tables and one-based choices. */
public final class SoraPane extends SourcePane {
    private final LuaVocabulary vocabulary = new LuaVocabulary();

    public SoraPane(Context context) { super(context); }

    public MinimapViewport minimapViewport() {
        return new SoraViewport(this);
    }

    public LuaVocabulary wordList() { return vocabulary; }

    public LuaVocabulary wordsForInput() {
        return inputPending() && vocabulary.isReady() ? vocabulary : null;
    }

    public void showCompletionRows(LuaTable rows, CompletionChoice callback) {
        if (rows == null || rows.rawlen() == 0) {
            hideCompletionRows();
            return;
        }
        // Preserve ListView's lazy binding even for classes with thousands of methods.
        showCandidates(new AbstractList<>() {
            final int count = rows.rawlen();
            @Override public int size() { return count; }
            @Override public CompletionItem get(int index) {
                var row = rows.rawget(index + 1);
                return new CompletionItem(row.rawget("label").tojstring(), row.rawget("kind").optjstring(""),
                        row.rawget("selectable").toboolean(), row.rawget("detail").optjstring(""),
                        row.rawget("index").optint(0), row.rawget("active").optjstring(""),
                        row.rawget("valueType").optjstring(""), row.rawget("source").optjstring(""),
                        row.rawget("origin").optjstring(""), row.rawget("action").optjstring(""));
            }
        }, index -> callback.choose(index + 1));
    }

    public LuaTable syntaxProblems() {
        return LegacyDiagnostics.problems(problemSnapshot());
    }

    public void setModuleDiagnostics(String source, LuaTable items, String titleFormat, String messageFormat) {
        applyModuleDiagnostics(source, LegacyDiagnostics.members(items), titleFormat, messageFormat);
    }
}
