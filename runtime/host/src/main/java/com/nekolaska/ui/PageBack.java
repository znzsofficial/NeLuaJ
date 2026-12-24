package com.nekolaska.ui;

import java.util.function.BooleanSupplier;

/** One main-thread registration per interactive interval. A detached callback stays inert. */
public final class PageBack {
    public interface Host {
        Runnable installPageBack(PageBack callback);
    }

    private final BooleanSupplier active, consume;
    private Runnable remove;
    private boolean dispatching;

    PageBack(Host host, BooleanSupplier active, BooleanSupplier consume) {
        this.active = active;
        this.consume = consume;
        remove = host.installPageBack(this);
    }

    public void dispatch(Runnable fallback) {
        if (remove == null || dispatching || !active.getAsBoolean()) return;
        dispatching = true;
        try {
            if (!consume.getAsBoolean() && remove != null && active.getAsBoolean()) fallback.run();
        } finally {
            dispatching = false;
        }
    }

    void close() {
        Runnable detach = remove;
        remove = null;
        if (detach != null) detach.run();
    }
}
