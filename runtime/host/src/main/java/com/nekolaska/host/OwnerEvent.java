package com.nekolaska.host;

import org.luajvm.compiler.Opcodes;
import org.luajvm.core.*;
import org.luajvm.vm.LuaCall;
import org.luajvm.vm.LuaVM;

import java.util.ArrayDeque;
import java.util.Arrays;

/** A VM stack, never a Java coroutine thread. An event only yields at a direct VM call
 * to await. Each such instruction already saved its return PC and result arity. */
final class OwnerEvent extends LuaThread {
    // The only Java calls we can finish after their Java stack has unwound are
    // __nl_await(body) and LuaControl's protected body / catch. They have explicit
    // return conventions. The handler itself remains in the original VM argument slots.
    private static final class Boundary {
        final CallInfo call;
        final int level;
        final boolean protect;
        LuaValue handler;

        Boundary(CallInfo call, int level, LuaValue handler) {
            this.call = call;
            this.level = level;
            this.protect = handler != null;
            this.handler = handler;
        }
    }

    // Escape the Java bridge without being mistaken for a catchable Lua failure.
    private static final class Transfer extends Error {
        Transfer() { super(null, null, false, false); }
    }
    private static final Transfer TRANSFER = new Transfer();
    private final ArrayDeque<Boundary> parents = new ArrayDeque<>();
    interface Wait {}
    private Wait waiting;
    private final boolean child;
    private String resumedFrom = "";
    private boolean finished;
    private int cleanupPolls;

    OwnerEvent(Globals state, LuaFunction body, Runnable poll) {
        this(state, body, poll, false);
    }

    OwnerEvent(Globals state, LuaFunction body, Runnable poll, boolean child) {
        super(state, body);
        this.child = child;
        setInstructionProbe(poll);
    }

    Varargs gather(LuaAsync.Gather group) {
        waiting = group;
        pushCompiledRoot(group);
        throw TRANSFER;
    }

    private void endWait() {
        if (waiting instanceof LuaAsync.Gather group) {
            group.clearSlots();
            popCompiledRoot();
        }
        waiting = null;
    }

    void saveResults(LuaAsync.Gather group, int index) {
        // The initial function slot is 1. A child returns LUA_MULTRET into that slot.
        LuaTable tuple = new LuaTable(l_G);
        group.setuservalue(index, tuple);
        tuple.set("n", LuaValue.valueOf(top - 1));
        for (int i = 1; i < top; i++) tuple.rawset(i, stack[i]);
    }

    boolean canSuspend() {
        // LuaCall reentry (Java callbacks, metamethods, cleanup, etc.) has its own
        // native call depth. Never throw a transfer through an arbitrary Java caller.
        if (finished || nCcalls != 0 || nny != 0 || ci == base_ci || ci.isLua()) return false;
        CallInfo caller = ci.previous;
        if (caller == base_ci || !caller.isLua()) return false;
        int opcode = Opcodes.GET_OPCODE(instruction(caller));
        return opcode == Opcodes.OP_CALL || opcode == Opcodes.OP_TAILCALL;
    }

    void requireSuspendable() {
        if (!canSuspend()) throw new LuaError("Cannot await across a synchronous Java call");
    }

    private int instruction(CallInfo caller) {
        return CallInfo.ciFuncLua(this, caller).p.code[CallInfo.currentpc(caller)];
    }

    @Override public Varargs lua_yieldk(Varargs args) {
        requireSuspendable();
        waiting = args.arg1() instanceof LuaAsync.Suspension request ? request.requests : LuaAsync.keyed(args);
        throw TRANSFER;
    }

    Varargs await(LuaFunction body, Varargs args) {
        return descend(body, args, null);
    }

    Varargs protect(LuaFunction body, LuaValue handler) {
        return descend(body, NONE, handler.isnil() ? NIL : handler.checkfunction());
    }

    private Varargs descend(LuaFunction body, Varargs args, LuaValue handler) {
        if (parents.size() >= Globals.LUAI_MAXCCALLS) throw new LuaError("Async call depth exceeded");
        parents.push(new Boundary(ci, top, handler));
        push(body, args, LUA_MULTRET);
        throw TRANSFER;
    }

    private void push(LuaFunction body, Varargs args, int wanted) {
        if (!(body instanceof LuaClosure) || body.ownerGlobals != l_G)
            throw new LuaError("Expected a page VM closure");
        int base = top;
        LuaVM.checkStack(this, 1 + args.narg());
        stack[top++] = body;
        append(args);
        LuaCall.precall(this, base, wanted).callstatus |= CallInfo.CIST_FRESH;
    }

    private void append(Varargs args) {
        LuaVM.checkStack(this, args.narg());
        args.copyTo(stack, top, args.narg());
        top += args.narg();
    }

    /** Null means the event returned. Only host batches cross the owner thread boundary. */
    Wait step(Varargs values, Throwable failure) {
        if (finished || status != LUA_YIELD || l_G != Globals.currentExecution())
            throw new IllegalStateException("Inactive page event");
        LuaThread previous = l_G.running;
        l_G.running = this;
        status = LUA_OK;
        try {
            if (ci == base_ci) {
                push(func, values, child ? LUA_MULTRET : 0);
                func = null;
            } else {
                resumedFrom = failure == null ? AwaitTrace.site(this) : "";
                if (failure != null) {
                    try {
                        recover(waiting instanceof LuaAsync.Gather && failure instanceof LuaError lua
                                ? lua : new LuaError(LuaAsync.failure(l_G, this, failure)));
                    } finally { endWait(); }
                } else {
                    append(values);
                    endWait();
                    completeCall(values.narg());
                    finishChildren();
                }
            }
            while (ci != base_ci) {
                try {
                    LuaVM.execute(this, ci);
                    finishChildren();
                } catch (Transfer transfer) {
                    if (waiting != null) {
                        status = LUA_YIELD;
                        return waiting;
                    }
                    // A nested Lua body now owns the next instruction.
                } catch (LuaError error) {
                    recover(error);
                }
            }
            finished = true;
            return null;
        } catch (LuaError error) {
            String trace = AwaitTrace.capture(this);
            LuaValue cause = error.getMessageObject();
            if (trace.isEmpty() && !(cause instanceof LuaAsync.RequestFailure)) error.locateUncaught();
            LuaValue closed = unwind(cause);
            if (child) {
                if (closed != cause) throw new LuaError(closed);
                error.locateUncaught();
                throw error;
            }
            if (closed instanceof LuaAsync.RequestFailure request)
                throw new IllegalStateException(request.diagnostic());
            String message = closed == cause ? error.getMessage() : closed.toJavaString();
            throw LuaErrors.detached(AwaitTrace.appendSite(AwaitTrace.describe(message, trace),
                    "resumed from", resumedFrom), closed == cause ? error : null);
        } catch (OwnerLuaPage.LimitExceeded limit) {
            // Do not restart the page or allow a catch to intercept an exhausted budget.
            // Only the event's close stack gets a short, separate final allowance.
            cleanupPolls = 16;
            setInstructionProbe(() -> {
                if (--cleanupPolls <= 0) throw new OwnerLuaPage.LimitExceeded();
            });
            try { unwind(null); }
            catch (OwnerLuaPage.LimitExceeded | RuntimeException secondary) { limit.addSuppressed(secondary); }
            throw limit;
        } catch (RuntimeException failureInBridge) {
            // Close captured locals before the event releases its stack.
            unwind(LuaValue.valueOf(String.valueOf(failureInBridge.getMessage())));
            throw failureInBridge;
        } finally {
            l_G.running = previous;
        }
    }

    private void finishChildren() {
        while (ci != base_ci && !ci.isLua()) completeChild(parents.pop());
    }

    private void completeChild(Boundary parent) {
        int count = top - parent.level;
        if (parent.protect) {
            Varargs packed = LuaControl.pack(l_G, Varargs.of(Arrays.copyOfRange(stack, parent.level, top)));
            top = parent.level;
            append(packed);
            count = packed.narg();
        }
        completeCall(count);
    }

    private void completeCall(int count) {
        LuaCall.poscall(this, ci, count);
        int call = instruction(ci);
        // Match the VM's native tail-call return, including a variadic caller's delta.
        if (Opcodes.GET_OPCODE(call) == Opcodes.OP_TAILCALL) {
            int fixed = Opcodes.GETARG_C(call);
            if (fixed != 0) ci.func -= ci.nextraargs + fixed;
            LuaCall.poscall(this, ci, count);
        }
    }

    private void recover(LuaError error) {
        while (!parents.isEmpty()) {
            Boundary parent = parents.peek();
            if (parent.handler == null || parent.handler.isnil()) {
                parents.pop();
                continue;
            }
            LuaFunction handler = parent.handler.checkfunction();
            parent.handler = NIL; // a failure in catch belongs to the next outer try
            pendingError = null;
            ci = parent.call;
            LuaValue reason = LuaVM.closeUpvals(this, parent.level, error.getMessageObject());
            top = parent.level;
            push(handler, reason, LUA_MULTRET);
            return;
        }
        throw error;
    }

    // Cancellation bypasses catch and runs the VM's existing TBC stack (defer/finally).
    private LuaValue unwind(LuaValue reason) {
        finished = true;
        pendingError = null;
        return LuaVM.resetThread(l_G, this, reason);
    }

    void release() {
        try {
            if (!finished && status == LUA_YIELD) {
                LuaValue error = unwind(null);
                if (error != null) throw new IllegalStateException(error.toJavaString());
            }
        } finally {
            setInstructionProbe(null);
            func = null;
            endWait();
            parents.clear();
            status = LUA_OK;
            Arrays.fill(stack, NIL);
            top = 1;
        }
    }
}
