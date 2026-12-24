package com.nekolaska.host;

import com.nekolaska.runtime.PageJavaContext;
import org.luajvm.bind.Coercion;
import org.luajvm.core.Globals;
import org.luajvm.core.LuaError;
import org.luajvm.core.LuaFunction;
import org.luajvm.core.LuaValue;
import org.luajvm.core.Varargs;
import org.luajvm.vm.LuaCall;

import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Native page. Synchronous calls and event continuations share one owner and one Lua heap. */
public final class OwnerLuaPage implements AutoCloseable {
    private final Thread owner = Thread.currentThread();
    private Consumer<Globals> setup;
    private Runnable beforeStateClose;
    private OwnerRequests requests;
    private Globals state;
    private boolean active;
    private boolean started;
    private boolean resumed;
    private boolean handlingBack;
    private boolean handlingMenu;
    private boolean closed;
    private int remaining;

    // Escape Lua protection. A partially unwound VM must be discarded.
    static final class LimitExceeded extends Error {}

    public OwnerLuaPage(Consumer<Globals> setup, Runnable beforeStateClose) {
        this.setup = Objects.requireNonNull(setup);
        this.beforeStateClose = Objects.requireNonNull(beforeStateClose);
    }

    private void checkOwner() {
        if (Thread.currentThread() != owner)
            throw new IllegalStateException("Synchronous page requires its owner thread");
    }

    public PageJavaContext javaContext(ClassLoader loader, Consumer<Throwable> errors) {
        checkOwner();
        return PageJavaContext.synchronous(loader, this::enter, errors, requests == null ? null : requests::dispatch);
    }

    /** Opt in before start. post must enqueue onto the owner loop, even for immediate
     * replies, and hold delivery until the page is interactive (PageRequests.whenResumed). */
    public void enableRequests(LuaTaskHost.Requests provider, Consumer<Runnable> post, Consumer<Throwable> errors) {
        checkOwner();
        if (setup == null || requests != null) throw new IllegalStateException("Cannot enable page requests");
        requests = new OwnerRequests(this, provider, post, errors);
    }

    /** Run the entry module once. Only its exported function, if any, is invoked as a page. */
    public void startModule(String name) {
        checkOwner();
        Objects.requireNonNull(name);
        if (setup == null) throw new IllegalStateException("Page already started or closed");
        if (Globals.currentExecution() != null)
            throw new IllegalStateException("Cannot start inside another Lua page");
        Consumer<Globals> initialize = setup;
        setup = null;
        try {
            state = LuaTaskHost.newState();
            enter(() -> {
                if (requests != null) requests.install(state);
                initialize.accept(state);
                if (closed) return null;
                LuaValue entry = LuaCall.callNoYield(state.get("require"), LuaValue.valueOf(name)).arg1();
                // require caches true when the script completed without an export.
                if (closed || entry == LuaValue.TRUE) return null;
                if (!(entry instanceof LuaFunction))
                    throw new IllegalArgumentException("Synchronous page '" + name
                            + "' must return nothing, true or a function, got "
                            + (entry == LuaValue.FALSE ? "false" : entry.typeName()));
                if (entry instanceof PageJavaContext.AsyncHandler)
                    throw new IllegalArgumentException("Synchronous page cannot start an async entry");
                LuaCall.callNoYield(entry, (Varargs) LuaValue.NONE);
                return null;
            });
            started = !closed;
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    boolean interactive() { return resumed && !closed; }

    public void resume() { transition(true); }
    public void pause() { transition(false); }

    /** Registration remains visible while paused. Validate the hook only at dispatch. */
    public boolean hasBackHandler() {
        checkOwner();
        return started && !closed && (boolean) enter(() ->
                !state.rawget(LuaValue.valueOf("onBackPressed")).isnil());
    }

    /** The host reports hook failures and handles fallback for a still-open page. */
    public boolean backPressed() {
        checkOwner();
        if (handlingBack) return true;
        if (!interactive()) return false;
        handlingBack = true;
        try {
            return (boolean) enter(() -> consumed("onBackPressed", LuaValue.NONE));
        } finally {
            handlingBack = false;
        }
    }

    public boolean hasMenuHandler() {
        checkOwner();
        return started && !closed && (boolean) enter(() ->
                !state.rawget(LuaValue.valueOf("onCreateOptionsMenu")).isnil()
                        || !state.rawget(LuaValue.valueOf("onOptionsItemSelected")).isnil());
    }

    public void createOptionsMenu(Object menu) {
        checkOwner();
        if (!interactive() || handlingMenu) return;
        handlingMenu = true;
        try {
            enter(() -> hook("onCreateOptionsMenu", Coercion.toLua(menu)));
        } finally {
            handlingMenu = false;
        }
    }

    public boolean optionsItemSelected(Object item) {
        checkOwner();
        if (!interactive()) return false;
        if (handlingMenu) return true;
        handlingMenu = true;
        try {
            return (boolean) enter(() -> consumed("onOptionsItemSelected", Coercion.toLua(item)));
        } finally {
            handlingMenu = false;
        }
    }

    private boolean consumed(String name, Varargs args) {
        LuaValue result = hook(name, args);
        if (!result.isnil() && !result.isboolean())
            throw new IllegalArgumentException(name + " must return a boolean or nil, got " + result.typeName());
        return closed || result == LuaValue.TRUE;
    }

    private void transition(boolean visible) {
        checkOwner();
        if (closed || !started || visible == resumed) return;
        if (active) throw new IllegalStateException("Nested page lifecycle change");
        enter(() -> {
            // A failing hook must not cause the same platform transition to be replayed.
            resumed = visible;
            return hook(visible ? "onResume" : "onPause");
        });
    }

    private LuaValue hook(String name) {
        return hook(name, LuaValue.NONE);
    }

    private LuaValue hook(String name, Varargs args) {
        LuaValue fn = state.rawget(LuaValue.valueOf(name));
        if (fn.isnil()) return LuaValue.NIL;
        if (!(fn instanceof LuaFunction) || fn instanceof PageJavaContext.AsyncHandler)
            throw new IllegalArgumentException(name + " expects a synchronous function");
        return LuaCall.callNoYield(fn, args).arg1();
    }

    /** For PageJavaContext.synchronous. Nested calls share the outer VM instruction budget. */
    public Object enter(Supplier<Object> callback) {
        checkOwner();
        if (closed || state == null) throw new IllegalStateException("Page unavailable");
        Globals current = Globals.currentExecution();
        if (current != null && current != state) throw new IllegalStateException("Foreign Lua page");
        if (active) return callback.get();
        active = true;
        Throwable primary = null;
        try {
            return runBudgeted(callback);
        } catch (RuntimeException | Error failure) {
            primary = failure;
            throw failure;
        } finally {
            active = false;
            if (closed) {
                try { dispose(); }
                catch (RuntimeException | Error failure) {
                    if (primary == null) throw failure;
                    if (primary != failure) primary.addSuppressed(failure);
                }
            }
        }
    }

    void pollInstructions() {
        if (--remaining <= 0) {
            started = false;
            closed = true;
            throw new LimitExceeded();
        }
    }

    private Object runBudgeted(Supplier<Object> callback) {
        // One VM poll per 1024 instructions. Blocking Java calls cannot be preempted.
        remaining = 1024;
        state.running.setInstructionProbe(this::pollInstructions);
        try {
            Object result = state.withExecutionLock(callback::get);
            // A reflected Java method can catch or translate a nested callback failure.
            if (remaining <= 0) throw new LimitExceeded();
            return result;
        } catch (LimitExceeded | RuntimeException failure) {
            if (remaining <= 0)
                throw new IllegalStateException("Synchronous page instruction limit exceeded", failure);
            if (failure instanceof LuaError error) error.locateUncaught();
            throw failure;
        } finally {
            state.running.setInstructionProbe(null);
        }
    }

    @Override public void close() {
        checkOwner();
        if (closed) return;
        closed = true;
        setup = null;
        // A Java setter may destroy the page while Lua is on the stack.
        if (!active) dispose();
        else if (requests != null) requests.stop();
    }

    private void dispose() {
        Globals previous = state;
        Runnable cleanup = beforeStateClose;
        beforeStateClose = null;
        OwnerRequests pending = requests;
        requests = null;
        try {
            if (pending != null) {
                if (previous == null) pending.close();
                else runBudgeted(() -> { pending.close(); return null; });
            }
            // closed already blocks proxy entry and recursive close. Run only after
            // the outer Lua stack has unwound, with a fresh instruction budget.
            if (started) runBudgeted(() -> hook("onDestroy"));
        } finally {
            state = null;
            if (previous == null) cleanup.run();
            else try {
                previous.runGuarded(cleanup);
            } finally {
                previous.close();
            }
        }
    }
}
