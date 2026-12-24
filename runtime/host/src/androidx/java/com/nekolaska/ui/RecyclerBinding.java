package com.nekolaska.ui;

import android.view.View;
import android.view.ViewGroup;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.nekolaska.ui.ListRows.Anchor;

/** Delegate identity, pagination and cell rendering to the same model used by ListView. */
final class RecyclerBinding extends RecyclerView.Adapter<RecyclerBinding.Holder> implements RecyclerPort {
    private final RecyclerView list;
    private final LinearLayoutManager layout;
    private Source source;
    private boolean queued;
    private final Runnable fill = () -> {
        queued = false;
        if (attached()) source.fill();
    };
    private final RecyclerView.OnScrollListener scroll = new RecyclerView.OnScrollListener() {
        @Override public void onScrolled(RecyclerView owner, int dx, int dy) {
            requestFill();
        }
    };

    // A page commit may rebind the same visible range without any scroll event.
    // Never run a Lua loader from RecyclerView's layout or prefetch callbacks.
    private void requestFill() {
        if (!queued && attached()) queued = list.post(fill);
    }

    RecyclerBinding(View view, Source source) {
        list = (RecyclerView) view;
        if (list.getAdapter() != null)
            throw new IllegalStateException("RecyclerView 已有自定义适配器");
        if (list.getLayoutManager() == null) list.setLayoutManager(new LinearLayoutManager(view.getContext()));
        if (!(list.getLayoutManager() instanceof LinearLayoutManager manager)
                || manager.getOrientation() != RecyclerView.VERTICAL || manager.getReverseLayout())
            throw new IllegalStateException("列表命令需要正向竖排 LinearLayoutManager 或 GridLayoutManager");
        layout = manager;
        this.source = source;
        setHasStableIds(true);
        list.setAdapter(this);
        list.addOnScrollListener(scroll);
    }

    static final class Holder extends RecyclerView.ViewHolder {
        Holder(View cell) {
            super(cell);
            cell.setLayoutParams(new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            cell.setOnClickListener(v -> {
                int position = getBindingAdapterPosition();
                if (position != RecyclerView.NO_POSITION && getBindingAdapter() instanceof RecyclerBinding owner
                        && owner.attached() && owner.list.isEnabled()) owner.source.click(v, position);
            });
        }
    }

    @Override public Holder onCreateViewHolder(ViewGroup parent, int type) { return new Holder(source.newCell()); }
    @Override public void onBindViewHolder(Holder holder, int position) {
        source.getView(position, holder.itemView, list);
        requestFill();
    }
    @Override public int getItemCount() { return source == null ? 0 : source.getCount(); }
    @Override public long getItemId(int position) { return source.getItemId(position); }
    @Override public boolean attached() {
        return source != null && list.getAdapter() == this && list.getLayoutManager() == layout;
    }
    @Override public boolean scrolling() { return list.getScrollState() != RecyclerView.SCROLL_STATE_IDLE; }
    @Override public int first() { return layout.findFirstVisibleItemPosition(); }
    @Override public int last() { return layout.findLastVisibleItemPosition(); }
    @Override public View firstCell() { return layout.findViewByPosition(first()); }
    @Override public int top(View cell) { return layout.getDecoratedTop(cell) - list.getPaddingTop(); }
    @Override public void publish(Anchor anchor) {
        notifyDataSetChanged();
        if (anchor != null) layout.scrollToPositionWithOffset(anchor.position(), anchor.top());
    }
    @Override public void close() {
        list.removeCallbacks(fill);
        list.removeOnScrollListener(scroll);
        if (list.getAdapter() == this) list.setAdapter(null);
        source = null;
    }
}
