package com.nekolaska.ui;

import android.view.View;
import android.view.ViewGroup;
import com.nekolaska.ui.ListRows.Anchor;

/** AndroidX is optional. Only the embedded and support hosts ship the adapter. */
interface RecyclerPort {
    interface Source {
        int getCount();
        long getItemId(int position);
        View newCell();
        View getView(int position, View recycled, ViewGroup parent);
        void click(View cell, int position);
        void fill();
    }

    static RecyclerPort attach(View view, Source source) {
        try {
            // Resolve only our host class, never a type from the project class loader.
            return Class.forName("com.nekolaska.ui.RecyclerBinding").asSubclass(RecyclerPort.class)
                    .getDeclaredConstructor(View.class, Source.class).newInstance(view, source);
        } catch (java.lang.reflect.InvocationTargetException failure) {
            if (failure.getCause() instanceof RuntimeException cause) throw cause;
            throw new IllegalStateException("RecyclerView 绑定失败", failure.getCause());
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("列表适配器需要 AndroidX 或 Material Runtime", failure);
        }
    }

    boolean attached();
    boolean scrolling();
    int first();
    int last();
    View firstCell();
    int top(View cell);
    void publish(Anchor anchor);
    void close();
}
