package com.nekolaska.ui;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;

/** One adapter's published rows, pending replacement and logical scroll position.
 * Owned by the UI thread. Only the previous replacement participates in key matching. */
final class ListRows {
    record Row(String key, String title, String detail, String badge, boolean highlighted) {
        Row {
            if (title == null) title = "";
            if (detail == null) detail = "";
            if (badge == null) badge = "";
        }

        // An explicit key and the implicit content of an unkeyed row are disjoint.
        Object identity() { return key == null ? this : key; }
    }

    record Anchor(long id, int position, int top) {}

    private ArrayList<Row> pending = new ArrayList<>();
    private List<Row> items = new ArrayList<>();
    private long[] ids = new long[0];
    private long nextId = 1;
    private Pages pages;

    int count() { return pages == null ? items.size() : pages.cache.isEmpty() ? 0 : pages.total; }

    Row item(int position) {
        if (position < 0 || position >= count()) return null;
        if (pages == null) return items.get(position);
        var page = pages.cache.get(pages.offset(position));
        return page == null ? null : page.get(position % pages.size);
    }

    long id(int position) {
        if (position < 0 || position >= count()) return Long.MIN_VALUE;
        return pages == null ? ids[position] : pages.base + position;
    }

    Anchor anchor(int position, int top) {
        long id = id(position);
        return id == Long.MIN_VALUE ? null : new Anchor(id, position, top);
    }

    boolean selectable(int position, long boundId) {
        return item(position) != null && id(position) == boundId;
    }

    void add(Row row) { pending.add(row); }

    private ArrayList<Row> takePending() {
        var result = pending;
        pending = new ArrayList<>();
        return result;
    }

    private long reserve(int count) {
        if (Long.MAX_VALUE - nextId < count) throw new IllegalStateException("List row ID limit reached");
        long first = nextId;
        nextId += count;
        return first;
    }

    /** A positive one-based position is an explicit jump. Otherwise preserve the first
     * visible row, falling back to a clamped position if the match was ambiguous or lost. */
    Anchor replace(int firstVisible, Anchor before) {
        var replacement = takePending();
        var nextIds = new long[replacement.size()];
        if (!items.isEmpty()) {
            var positions = new HashMap<Object,Integer>();
            for (int i = 0; i < replacement.size(); i++) {
                Object identity = replacement.get(i).identity();
                if (positions.put(identity, i) != null) positions.put(identity, -1);
            }
            for (int i = 0; i < items.size(); i++) {
                Integer position = positions.get(items.get(i).identity());
                if (position != null && position >= 0)
                    nextIds[position] = nextIds[position] == 0 ? ids[i] : -1;
            }
        }
        pages = null;
        items = replacement;
        ids = nextIds;
        int match = -1;
        for (int i = 0; i < ids.length; i++) {
            if (ids[i] <= 0) ids[i] = reserve(1);
            else if (before != null && ids[i] == before.id) match = i;
        }
        if (firstVisible > 0 && firstVisible <= count()) return anchor(firstVisible - 1, 0);
        if (before == null) return anchor(0, 0);
        if (match >= 0) return anchor(match, before.top);
        return anchor(Math.min(before.position, count() - 1), before.position < count() ? before.top : 0);
    }

    /** Pages in one cursor are immutable slots. Reserve IDs for slots, not loaded rows,
     * so placeholders and evicted pages retain identity without a per-row index. */
    void begin(int total, int size, int current) {
        if (size < 1 || size > 256 || current < 1 || current > total)
            throw new IllegalArgumentException("Invalid page dimensions");
        pages = new Pages(total, size, current - 1, reserve(total));
        items = new ArrayList<>();
        ids = new long[0];
        pending.clear();
    }

    Anchor commit(int offset, Anchor before) {
        if (pages == null || offset != pages.waiting || offset < 0
                || pending.size() != Math.min(pages.size, pages.total - offset)) {
            pending.clear();
            throw new IllegalArgumentException("Unexpected list page");
        }
        boolean first = pages.cache.isEmpty();
        pages.cache.put(offset, takePending());
        pages.waiting = -1;
        if (first) return anchor(pages.initial, 0);
        return before != null && id(before.position) == before.id ? before : null;
    }

    /** One outstanding request per list. Keep visible pages and a one-row margin. */
    int request(int first, int last) {
        if (pages == null || pages.waiting >= 0 || first < 0 || last < first || first >= pages.total) return -1;
        int start = pages.offset(Math.max(0, first - 1));
        int end = pages.offset(last >= pages.total - 1 ? pages.total - 1 : last + 1);
        var cache = pages.cache;
        for (var keys = cache.keySet().iterator(); cache.size() > 8 && keys.hasNext();) {
            int key = keys.next();
            if (key < start || key > end) keys.remove();
        }
        for (int position = start; ; position += pages.size) {
            if (!cache.containsKey(position)) {
                pages.waiting = position;
                return position;
            }
            if (position == end) return -1; // no increment past Integer.MAX_VALUE
        }
    }

    private static final class Pages {
        final int total, size, initial;
        final long base;
        final LinkedHashMap<Integer, ArrayList<Row>> cache = new LinkedHashMap<>();
        int waiting;

        Pages(int total, int size, int initial, long base) {
            this.total = total;
            this.size = size;
            this.initial = initial;
            this.base = base;
            waiting = offset(initial);
        }

        int offset(int position) { return position - position % size; }
    }
}
