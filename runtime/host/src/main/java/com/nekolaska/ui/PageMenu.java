package com.nekolaska.ui;

import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

/** A content toolbar keeps its menu. A window panel can be rebuilt by Android at any time. */
final class PageMenu<M, I> {
    private enum Source { NONE, TOOLBAR, ACTIVITY }
    private final BooleanSupplier active;
    private final Consumer<M> create;
    private final Predicate<I> select;
    private Source source = Source.NONE;
    private boolean missedCreation;

    PageMenu(BooleanSupplier active, Consumer<M> create, Predicate<I> select) {
        this.active = active;
        this.create = create;
        this.select = select;
    }

    void resume(Supplier<M> toolbar, Runnable invalidate) {
        if (!active.getAsBoolean()) return;
        if (toolbar != null) {
            if (source == Source.TOOLBAR) return;
            source = Source.TOOLBAR;
            create.accept(toolbar.get());
        } else if (source == Source.NONE || missedCreation) {
            source = Source.ACTIVITY;
            missedCreation = false;
            invalidate.run();
        }
    }

    boolean createActivityMenu(M menu) {
        if (source != Source.ACTIVITY) return false;
        if (!active.getAsBoolean()) {
            missedCreation = true;
            return false;
        }
        create.accept(menu);
        return true;
    }

    boolean selectActivityItem(I item) { return select(Source.ACTIVITY, item); }
    boolean selectToolbarItem(I item) { return select(Source.TOOLBAR, item); }

    private boolean select(Source origin, I item) {
        if (origin != source || !active.getAsBoolean()) return false;
        return select.test(item) || !active.getAsBoolean();
    }
}
