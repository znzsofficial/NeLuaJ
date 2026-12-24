package org.luajvm.vm;

import org.luajvm.core.CallInfo;
import org.luajvm.core.Globals;
import org.luajvm.core.LuaError;
import org.luajvm.core.LuaErrors;
import org.luajvm.core.LuaString;
import org.luajvm.core.LuaThread;
import org.luajvm.core.LuaValue;
import org.luajvm.core.Metamethod;
import org.luajvm.core.Varargs;

/** One generic loop or deferred closure on a synchronous compiled frame's close stack. */
public final class GenericFor {
    private final Globals globals;
    private final GenericFor outer;
    private final LuaValue iterator;
    private final LuaValue state;
    private LuaValue closing;
    private Varargs values;

    private GenericFor(Globals g, Varargs inputs, GenericFor outer, LuaValue closing) {
        globals = g;
        this.outer = outer;
        iterator = inputs.arg(1);
        state = inputs.arg(2);
        values = inputs.arg(3);
        this.closing = closing;
    }

    // A Lua iterator (including nil) is never Java null. Deferred callbacks
    // have no parameters, so they need neither a guard table nor a reason.
    private GenericFor(Globals g, LuaValue callback, GenericFor outer) {
        globals = g;
        this.outer = outer;
        iterator = state = null;
        closing = callback;
    }

    public static GenericFor defer(Globals g, LuaValue callback, GenericFor outer) {
        return new GenericFor(g, callback, outer);
    }

    public static GenericFor start(Globals g, Varargs inputs, GenericFor outer) {
        LuaValue closing = inputs.arg(4);
        if (!closing.toboolean()) closing = null;
        else if (Metamethod.getTmByObj(g.running, closing, Metamethod.CLOSE) == null) {
            LuaErrors.runErrorWithInfo("variable '(for state)' got a non-closable value");
        }
        return new GenericFor(g, inputs, outer, closing);
    }

    public boolean advance() {
        globals.running.pollCancellation();
        // TFORCALL shares the read-only first variable with the control slot.
        values = invoke(iterator, Varargs.of(state, values.arg1()));
        return !values.arg1().isnil();
    }

    public LuaValue value(int oneBased) {
        return values.arg(oneBased);
    }

    // Keep invokeCompiled's explicit Globals and __call resolution across this
    // non-yieldable boundary, including when the caller is a coroutine.
    private Varargs invoke(LuaValue target, Varargs args) {
        LuaThread thread = globals.running;
        int saved = thread.nny;
        thread.nny++;
        try {
            return LuaCall.invokeCompiled(globals, target, args);
        } finally {
            thread.nny = saved;
        }
    }

    public GenericFor close() {
        close(null);
        return outer;
    }

    public GenericFor leave(int count) {
        GenericFor current = this;
        while (count-- > 0) current = current.close();
        return current;
    }

    private void close(Throwable failure) {
        LuaValue object = closing;
        if (object == null) return;
        // The generated catch handler may still point here if __close throws.
        closing = null;
        if (iterator == null) {
            if (failure instanceof LuaError error) error.ensureSnapshot();
            invoke(object, LuaValue.NONE);
            return;
        }
        LuaValue method = Metamethod.getTmByObj(globals.running, object, Metamethod.CLOSE);
        Varargs args = failure == null ? object : Varargs.of(object, reason(failure));
        invoke(method == null ? LuaValue.NIL : method, args);
    }

    private static LuaValue reason(Throwable failure) {
        if (failure instanceof LuaError error) {
            error.ensureSnapshot(); // The next call may reuse the failing frame.
            if (error.luaError != null) return error.luaError;
        }
        String message = failure.getMessage();
        return message == null ? LuaValue.NIL : LuaString.newStr(message);
    }

    public static void closeAll(GenericFor current) {
        rethrow(unwind(current, null));
    }

    public static Varargs returning(Varargs values, GenericFor current, Protected region) {
        if (current == null || region != null && current == region.outer) {
            if (region != null) region.leave(current);
            return values;
        }
        LuaThread thread = current.globals.running;
        thread.pushCompiledRoot(values);
        try {
            if (region == null) closeAll(current);
            else region.leave(current);
            return values;
        } finally {
            thread.popCompiledRoot();
        }
    }

    private static void rethrow(Throwable failure) {
        if (failure instanceof RuntimeException e) throw e;
        if (failure instanceof Error e) throw e;
        if (failure != null) throw new RuntimeException(failure);
    }

    public static Throwable unwind(GenericFor current, Throwable failure) {
        return unwindTo(current, null, failure);
    }

    private static Throwable unwindTo(GenericFor current, Protected region, Throwable failure) {
        GenericFor stop = region == null ? null : region.outer;
        if (region != null) failure = region.restore(failure);
        for (; current != stop; current = current.outer) {
            LuaThread thread = current.globals.running;
            LuaValue root = failure instanceof LuaError error ? error.getMessageObject() : null;
            if (root != null) thread.pushCompiledRoot(root);
            try {
                current.close(failure);
            } catch (Throwable replacement) {
                if (failure == null || failure instanceof LuaError && !(failure instanceof LuaThread.CloseSelf)) {
                    failure = region == null ? replacement : region.restore(replacement);
                }
            } finally {
                if (root != null) thread.popCompiledRoot();
            }
        }
        return failure;
    }

    /** The saved head includes finally. Only guards above it belong to the
     * protected body; catch and finally must see the enclosing stack. */
    public static final class Protected {
        public final GenericFor outer;
        private final LuaThread thread;
        private final int calls, nny, level;
        private final CallInfo frame;
        private final byte hooks;

        public Protected(Globals globals, GenericFor outer) {
            this.outer = outer;
            thread = globals.running;
            calls = thread.nCcalls;
            level = thread.top;
            frame = thread.ci;
            hooks = thread.allowhook;
            nny = thread.nny++;
        }

        public GenericFor leave(GenericFor current) {
            // A failing close still belongs to this protected range. The
            // handler resumes unwinding after restoring the failing VM call.
            while (current != outer) current = current.close();
            thread.nny = nny;
            return outer;
        }

        // Like BaseLib.tryLua, restore the call site before closing VM
        // upvalues. A failed VM callee closes before its caller's defers.
        private Throwable restore(Throwable failure) {
            if (!(failure instanceof LuaError error) || error instanceof LuaThread.CloseSelf) return failure;
            error.ensureSnapshot();
            thread.nCcalls = calls;
            thread.nny = nny + 1;
            thread.pendingError = null;
            thread.ci = frame;
            thread.allowhook = hooks;
            LuaValue object = error.getMessageObject();
            if (object == null || object.isnil()) object = LuaString.newStr("<no error object>");
            try {
                LuaValue closed = LuaVM.closeUpvals(thread, level, object, false);
                LuaVM.shrinkStack(thread);
                thread.top = level;
                return closed == error.getMessageObject() ? error : new LuaError(closed);
            } catch (Throwable replacement) {
                return replacement;
            }
        }

        public LuaValue recover(GenericFor current, Throwable failure, boolean handler) throws Throwable {
            try {
                failure = unwindTo(current, this, failure);
                if (handler && failure instanceof LuaError error && !(error instanceof LuaThread.CloseSelf))
                    return error.getMessageObject();
                throw failure;
            } finally {
                thread.nny = nny;
            }
        }
    }
}
