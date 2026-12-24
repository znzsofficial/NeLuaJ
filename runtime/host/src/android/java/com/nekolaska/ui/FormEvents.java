package com.nekolaska.ui;

import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.TextView;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.function.Consumer;

/** Main-thread bindings. Only immutable values enter the page's Java proxy dispatcher. */
final class FormEvents implements AutoCloseable, com.nekolaska.layout.LayoutRenderer.FormWriter {
    private final Map<View,Runnable> detach = new IdentityHashMap<>();
    private final Map<EditText,Consumer<String>> snapshots = new IdentityHashMap<>();
    private final Map<EditText,Consumer<String>> handlers = new IdentityHashMap<>();
    private boolean writing;

    void observe(EditText input, Consumer<String> snapshot) {
        snapshots.put(input, snapshot);
        watch(input);
    }

    void listen(EditText input, Consumer<String> changed) {
        if (changed == null) remove(input);
        else {
            handlers.put(input, changed);
            watch(input);
        }
    }

    private void watch(EditText input) {
        if (detach.containsKey(input)) return;
        TextWatcher watcher = new TextWatcher() {
            public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
            public void onTextChanged(CharSequence text, int start, int before, int count) {}
            public void afterTextChanged(Editable text) {
                if (writing) return;
                String value = text.toString();
                Consumer<String> snapshot = snapshots.get(input);
                if (snapshot != null) snapshot.accept(value);
                Consumer<String> changed = handlers.get(input);
                if (changed != null) changed.accept(value);
            }
        };
        input.addTextChangedListener(watcher);
        detach.put(input, () -> input.removeTextChangedListener(watcher));
    }

    void listen(CompoundButton toggle, Consumer<Boolean> changed) {
        remove(toggle);
        if (changed == null) return;
        toggle.setOnCheckedChangeListener((view, checked) -> {
            if (!writing) changed.accept(checked);
        });
        detach.put(toggle, () -> toggle.setOnCheckedChangeListener(null));
    }

    @Override public void text(TextView view, String value) {
        if (view instanceof EditText && view.getText().toString().equals(value)) return;
        writing = true;
        try { view.setText(value); }
        finally { writing = false; }
    }

    @Override public void checked(CompoundButton view, boolean value) {
        writing = true;
        try { view.setChecked(value); }
        finally { writing = false; }
    }

    void remove(View view) {
        if (view instanceof EditText input) {
            handlers.remove(input);
            if (snapshots.containsKey(input)) return;
        }
        Runnable cleanup = detach.remove(view);
        if (cleanup != null) cleanup.run();
    }

    @Override public void close() {
        detach.values().forEach(Runnable::run);
        detach.clear();
        snapshots.clear();
        handlers.clear();
    }
}
