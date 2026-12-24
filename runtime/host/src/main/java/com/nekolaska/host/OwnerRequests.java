package com.nekolaska.host;

import com.nekolaska.async.TaskScope;
import com.nekolaska.runtime.PageJavaContext;
import org.luajvm.core.*;
import org.luajvm.vm.LuaCall;

import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

/** Register and release off the page thread. Only the owner touches handles and callback roots. */
final class OwnerRequests {
    private static final int ACTIVE = 8, CAPACITY = 32;

    private static final class Handle extends LuaUserdata {
        final Delivery delivery = new Delivery();
        TaskScope.Handle ticket;
        String launchedAt = "";
        final Group parent;
        final int index;
        Group children;
        boolean cancelled;
        Handle() { this(null, 0, false); }
        Handle(Group parent, int index, boolean launchedGroup) {
            super(new Object(), launchedGroup ? 1 : 0);
            this.parent = parent;
            this.index = index;
        }
        boolean waiting() { return ticket != null || children != null; }
        boolean launchedGroup() { return nuvalue == 1; }
        Handle root() {
            Handle current = this;
            while (current.parent != null) current = current.parent.owner;
            return current;
        }
    }

    /** A suspended parent holds no TaskScope ticket. Only leaves submit host work. */
    private static final class Group {
        final Handle owner;
        final LuaAsync.Gather tasks;
        final Handle[] children;
        GroupDeadline deadline;
        int next, remaining;

        Group(Handle owner, LuaAsync.Gather tasks) {
            this.owner = owner;
            this.tasks = tasks;
            children = new Handle[tasks.nuvalue];
            remaining = children.length;
            for (int i = 0; i < remaining; i++) children[i] = new Handle(this, i + 1, false);
        }

        void disarm() {
            if (deadline != null) deadline.close();
            deadline = null;
        }

        static Group expired(Handle handle) {
            Group expired = null;
            // A parent that has already expired must not resume a nested catch.
            for (Group group = handle.children != null ? handle.children : handle.parent;
                 group != null; group = group.owner.parent) {
                if (group.deadline != null && group.deadline.expired()) expired = group;
            }
            return expired;
        }
    }

    // Only the envelope goes into the owner queue. Even if that queue stops draining,
    // cancellation or page teardown can drop the reply and its entire object graph.
    static final class Delivery implements Runnable {
        volatile Consumer<TaskScope.Result<Object[]>> receiver;
        Runnable start;
        private TaskScope.Result<Object[]> pending;
        private boolean discarded;
        void begin() {
            Runnable action = start;
            start = null;
            if (action != null) action.run();
        }
        void enqueue(Consumer<Runnable> post, TaskScope.Result<Object[]> result) {
            synchronized (this) {
                if (result.status == TaskScope.Status.CANCELLED || receiver == null) return;
                // Cancel may have lost the ticket race before this provider finished
                // its cleanup. Still post the slot release, but never restore the data.
                if (!discarded) pending = result;
            }
            post.accept(this);
        }
        synchronized boolean hasReply() { return pending != null; }
        synchronized void discard() {
            discarded = true;
            pending = null;
        }
        synchronized void detach() {
            receiver = null;
            start = null;
            pending = null;
        }
        @Override public void run() {
            TaskScope.Result<Object[]> result;
            synchronized (this) {
                if (!discarded && !hasReply()) return;
                result = pending;
                pending = null;
                discarded = false;
            }
            // A null result only drains a slot whose ticket was cleared by the owner.
            var target = receiver;
            if (target != null) target.accept(result);
        }
    }

    // External providers may retain the reply after cancellation. A settled ticket retains no job.
    private record Reply(TaskScope.Completion<Object[]> ticket) implements LuaTaskHost.Reply {
        @Override public boolean isActive() { return !ticket.isDone(); }
        @Override public void success(Object... values) {
            ticket.success(values == null ? new Object[]{null} : values.clone());
        }
        @Override public void failure(Throwable cause) { ticket.failure(cause); }
    }

    private final OwnerLuaPage page;
    private final LuaTaskHost.Requests provider;
    private final Consumer<Runnable> post;
    private final Consumer<Throwable> errors;
    private final ExecutorService serial = Executors.newSingleThreadExecutor();
    private final ScheduledThreadPoolExecutor timer = new ScheduledThreadPoolExecutor(1);
    private final TaskScope scope;
    private final BackgroundTasks background;
    private final Set<Handle> live = new HashSet<>();
    private Globals state;
    private boolean stopped;
    private Handle driving;

    OwnerRequests(OwnerLuaPage page, LuaTaskHost.Requests provider, Consumer<Runnable> post, Consumer<Throwable> errors) {
        this.page = page;
        this.provider = Objects.requireNonNull(provider);
        this.post = Objects.requireNonNull(post);
        this.errors = Objects.requireNonNull(errors);
        background = new BackgroundTasks(errors);
        timer.setRemoveOnCancelPolicy(true);
        scope = new TaskScope(serial, timer, ACTIVE, CAPACITY - ACTIVE, errors);
    }

    void install(Globals g) {
        state = g;
        LuaTable api = g.get("Task").checktable();
        LuaAsync.installGather(api);
        api.set("launch", new LuaFunction() {
            @Override public Varargs call(Varargs args) {
                if (stopped) throw new LuaError("Page closed");
                if (args.narg() != 2) throw new LuaError("Task.launch expects a request and a callback");
                LuaFunction callback = LuaAsync.validateCallback(args.arg(2));
                if (args.arg1() instanceof LuaAsync.Gather group) return launchGroup(group, callback);
                if (live.size() >= CAPACITY) throw new LuaError("Task limit reached");
                Handle handle = new Handle();
                handle.launchedAt = AwaitTrace.site(state.running);
                handle.delivery.receiver = result -> deliver(handle, result);
                state.registry.rawset(handle, callback);
                live.add(handle);
                try {
                    LuaAsync.submitRequest(args.arg1(), batch -> submit(handle, batch));
                    return handle;
                } catch (RejectedExecutionException rejected) {
                    throw new LuaError(rejected.getMessage());
                } finally {
                    if (handle.ticket == null) remove(handle);
                }
            }
        });
        api.set("cancel", new LuaFunction() {
            @Override public Varargs call(Varargs args) {
                Handle handle = handle(args);
                if (handle.launchedGroup()) {
                    if (!active(handle)) return FALSE;
                    handle.cancelled = true;
                    // A child can cancel its own group. Unwind it only after its VM turn ends.
                    if (driving != handle) cancelGroup(handle);
                    return TRUE;
                }
                if (handle.ticket == null) return FALSE;
                // If the reply already won, keep its slot until the posted message drains.
                if (handle.ticket.cancel()) remove(handle);
                else {
                    handle.ticket = null;
                    handle.delivery.discard();
                    state.registry.rawset(handle, NIL);
                }
                return TRUE;
            }
        });
        api.set("isActive", new LuaFunction() {
            @Override public Varargs call(Varargs args) { return valueOf(active(handle(args))); }
        });
        background.install(g, api);
    }

    private boolean active(Handle handle) {
        return !stopped && !handle.cancelled && (handle.launchedGroup() ? live.contains(handle) : handle.ticket != null);
    }

    private Handle launchGroup(LuaAsync.Gather tasks, LuaFunction callback) {
        LuaAsync.validate(tasks);
        if (tasks.nuvalue + 1 > CAPACITY - live.size()) throw new LuaError("Task limit reached");
        Handle handle = new Handle(null, 0, true);
        handle.launchedAt = AwaitTrace.site(state.running);
        state.registry.rawset(handle, callback);
        handle.setuservalue(1, tasks);
        live.add(handle);
        try {
            Group group = openGroup(handle, tasks);
            handle.delivery.start = () -> wake(group);
            post.accept(handle.delivery::begin);
            tasks.used = true;
            return handle;
        } catch (RuntimeException | Error failure) {
            remove(handle);
            throw failure;
        }
    }

    private Group openGroup(Handle owner, LuaAsync.Gather tasks) {
        Group group = new Group(owner, tasks);
        if (tasks.timeout > 0) group.deadline = new GroupDeadline(tasks.timeout, timer, post, () -> wake(group));
        owner.children = group;
        for (Handle child : group.children) live.add(child);
        return group;
    }

    private void wake(Group group) {
        Handle owner = group.owner;
        if (stopped || owner.children != group) return;
        try {
            page.enter(() -> {
                advance(owner, event(owner), LuaValue.NONE, null);
                return null;
            });
        } catch (RuntimeException | StackOverflowError failure) { errors.accept(failure); }
    }

    private OwnerEvent event(Handle handle) {
        return handle.launchedGroup() ? null : (OwnerEvent) state.registry.rawget(handle);
    }

    private void cancelGroup(Handle handle) {
        if (handle.children != null) detachChildren(handle.children);
        remove(handle);
    }

    private void submit(Handle handle, RequestBatch batch) {
        Delivery delivery = handle.delivery;
        handle.ticket = scope.<Object[]>submit(0, ticket ->
                batch.start(provider, new Reply(ticket), errors, timer, () -> !ticket.isDone()),
                result -> delivery.enqueue(post, result));
        for (Group group = handle.parent; group != null; group = group.owner.parent)
            if (group.deadline != null) group.deadline.track(handle.ticket);
    }

    private void clearTicket(Handle handle) {
        if (handle.ticket == null) return;
        for (Group group = handle.parent; group != null; group = group.owner.parent)
            if (group.deadline != null) group.deadline.untrack(handle.ticket);
        handle.ticket = null;
    }

    /** An outer click runs up to its first wait. A click triggered by a setter or by
     * another event gets a fresh turn, after the original Java stack has returned. */
    void dispatch(PageJavaContext.Event event) {
        if (stopped) throw new LuaError("Page closed");
        if (live.size() >= CAPACITY) throw new LuaError("Task limit reached");
        Handle handle = new Handle();
        live.add(handle);
        // Snapshot a table listener's selected method before a nested setter can change it.
        state.registry.rawset(handle, event.handler(state));
        if (page.interactive() && state.running.isMainThread() && state.running.ci == state.running.base_ci) {
            begin(handle, event);
        } else {
            handle.delivery.start = () -> {
                try {
                    page.enter(() -> { begin(handle, event); return null; });
                } catch (Exception | StackOverflowError failure) {
                    errors.accept(failure);
                }
            };
            try { post.accept(handle.delivery::begin); }
            catch (RuntimeException rejected) { remove(handle); throw rejected; }
        }
    }

    private void begin(Handle handle, PageJavaContext.Event event) {
        try {
            if (event.detached()) return;
            LuaFunction handler = state.registry.rawget(handle).checkfunction();
            var stack = new OwnerEvent(state, LuaAsync.entry(handler), page::pollInstructions);
            state.registry.rawset(handle, stack);
            handle.delivery.receiver = result -> deliver(handle, result);
            advance(handle, stack, LuaPage.arguments(state, event.arguments(), true), null);
        } finally {
            if (!handle.waiting()) remove(handle);
        }
    }

    private void advance(Handle handle, OwnerEvent stack, Varargs values, Throwable failure) {
        Handle previous = driving;
        driving = handle.root();
        try {
            drive(handle, stack, values, failure);
            if (driving.cancelled) cancelGroup(driving);
        } catch (RuntimeException | Error problem) {
            // A leaf's delivery can resume several parents. Its own finally block
            // cannot release an ancestor that exited with an uncaught error.
            if (!stopped) {
                try { cancelGroup(driving); }
                catch (RuntimeException | Error cleanup) {
                    if (problem != cleanup) problem.addSuppressed(cleanup);
                }
            }
            throw problem;
        } finally {
            driving = previous;
        }
    }

    private void drive(Handle handle, OwnerEvent stack, Varargs values, Throwable failure) {
        // Trampoline: synchronous children and repeated gathers never grow the Java stack.
        while (!stopped && !driving.cancelled) {
            Group expired = Group.expired(handle);
            if (expired != null) {
                handle = expired.owner;
                handle.children = null;
                cancelChildren(expired);
                stack = event(handle);
                values = LuaValue.NONE;
                failure = new TimeoutException("Task group timed out");
                continue;
            }
            // A callback launch has a group root but no suspended Lua caller.
            if (stack == null && handle.children == null) {
                finishLaunch(handle, values, failure);
                return;
            }
            Group parent = handle.parent;
            RuntimeException failed = null;
            boolean done = false;
            try {
                OwnerEvent.Wait wait = stack == null ? null : stack.step(values, failure);
                if (stopped || driving.cancelled) return;
                if (Group.expired(handle) != null) continue;
                if (wait instanceof RequestBatch batch) submit(handle, batch);
                else if (wait instanceof LuaAsync.Gather tasks) {
                    if (tasks.nuvalue > CAPACITY - live.size()) {
                        values = LuaValue.NONE;
                        failure = new RejectedExecutionException("Task limit reached");
                        continue;
                    }
                    openGroup(handle, tasks);
                } else if (stack != null) {
                    if (parent != null) stack.saveResults(parent.tasks, handle.index);
                    done = true;
                }
            } catch (RuntimeException problem) {
                if (driving.cancelled || stopped) return;
                if (Group.expired(handle) != null) continue;
                if (parent == null) throw problem;
                // Sibling cleanup may run the collector before the parent's catch.
                if (problem instanceof LuaError lua) parent.tasks.setuservalue(handle.index, lua.getMessageObject());
                failed = problem;
                done = true;
            }

            if (done) {
                remove(handle);
                if (parent == null) return;
                if (failed != null || --parent.remaining == 0) {
                    handle = parent.owner;
                    handle.children = null;
                    parent.disarm();
                    stack = event(handle);
                    if (failed != null) cancelChildren(parent);
                    values = failed == null ? parent.tasks.results() : LuaValue.NONE;
                    failure = failed;
                    continue;
                }
            }

            // A nested group may be waiting on every leaf. Start its outer siblings too.
            Group group = handle.children != null ? handle.children : parent;
            while (group != null && group.next == group.children.length) group = group.owner.parent;
            if (group == null) return;
            handle = group.children[group.next++];
            stack = new OwnerEvent(state, group.tasks.body(handle.index), page::pollInstructions, true);
            state.registry.rawset(handle, stack);
            Handle child = handle;
            handle.delivery.receiver = reply -> deliver(child, reply);
            values = group.tasks.arguments(handle.index);
            group.tasks.started(handle.index);
            failure = null;
        }
    }

    private Handle handle(Varargs args) {
        if (!(args.arg1() instanceof Handle handle) || handle.owner() != state)
            throw new LuaError("Expected a task handle from this page");
        return handle;
    }

    private void detachChildren(Group group) {
        group.disarm();
        // Invalidate every ticket before running any sibling's Lua cleanup.
        for (Handle child : group.children) if (child != null) {
            child.delivery.detach();
            if (child.ticket != null) child.ticket.cancel();
            if (child.children != null) detachChildren(child.children);
        }
    }

    private void cancelChildren(Group group) {
        detachChildren(group);
        releaseChildren(group);
    }

    private void releaseChildren(Group group) {
        for (Handle child : group.children) if (child != null) {
            try { remove(child); }
            catch (RuntimeException | StackOverflowError failure) { errors.accept(failure); }
        }
    }

    private void remove(Handle handle) {
        if (!live.remove(handle)) return;
        if (handle.parent != null) handle.parent.children[handle.index - 1] = null;
        handle.delivery.detach();
        clearTicket(handle);
        try {
            if (handle.children != null) {
                handle.children.disarm();
                releaseChildren(handle.children);
                handle.children = null;
            }
            if (state.registry.rawget(handle) instanceof OwnerEvent event) event.release();
        } finally {
            if (handle.launchedGroup()) {
                // A Lua local may keep the consumed group or its handle indefinitely.
                // Failed admission leaves the original group available for a retry.
                if (handle.getuservalue(1) instanceof LuaAsync.Gather tasks && tasks.used) tasks.clearSlots();
                handle.setuservalue(1, LuaValue.NIL);
            }
            state.registry.rawset(handle, LuaValue.NIL);
        }
    }

    private void deliver(Handle handle, TaskScope.Result<Object[]> result) {
        try {
            page.enter(() -> {
                if (handle.ticket == null) {
                    handle.delivery.receiver = null;
                    live.remove(handle);
                    return null;
                }
                // Keep the closure rooted while converting rows and other allocating values.
                LuaValue callback = state.registry.rawget(handle);
                if (callback instanceof OwnerEvent event) {
                    clearTicket(handle);
                    try {
                        Throwable problem = result.error;
                        Varargs values = LuaValue.NONE;
                        if (problem == null) {
                            try { values = BackgroundClosure.unpack(state, result.value, false); }
                            catch (IllegalArgumentException invalid) { problem = invalid; }
                        }
                        advance(handle, event, values, problem);
                    } finally {
                        if (!handle.waiting()) remove(handle);
                    }
                    return null;
                }
                Varargs args;
                try { args = arguments(result); }
                finally { remove(handle); }
                invokeCallback(handle, callback, args);
                return null;
            });
        } catch (Exception | StackOverflowError failure) {
            errors.accept(failure);
        }
    }

    private void finishLaunch(Handle handle, Varargs values, Throwable failure) {
        LuaValue callback = state.registry.rawget(handle);
        Varargs args;
        if (failure instanceof LuaError lua && lua.getMessageObject() instanceof LuaAsync.RequestFailure request) {
            args = Varargs.of(LuaValue.NIL, request.rawget(LuaValue.valueOf("message")));
        } else args = failure == null ? values : failureArguments(failure);
        state.running.pushCompiledRoot(callback);
        state.running.pushCompiledRoot(args);
        try {
            remove(handle);
            invokeCallback(handle, callback, args);
        } finally {
            state.running.popCompiledRoot();
            state.running.popCompiledRoot();
        }
    }

    private void invokeCallback(Handle handle, LuaValue callback, Varargs args) {
        try { LuaCall.callNoYield(callback, args); }
        catch (LuaError error) {
            error.locateUncaught();
            throw new IllegalStateException(AwaitTrace.appendSite(error.getMessage(), "launched at", handle.launchedAt));
        }
    }

    private static Varargs failureArguments(Throwable error) {
        String message = error.getMessage();
        return Varargs.of(LuaValue.NIL, LuaValue.valueOf(message == null ? error.getClass().getSimpleName() : message));
    }

    private Varargs arguments(TaskScope.Result<Object[]> result) {
        if (result.error != null) {
            return failureArguments(result.error);
        }
        return BackgroundClosure.unpack(state, result.value, false);
    }

    void stop() {
        if (stopped) return;
        stopped = true;
        background.close();
        scope.close(() -> {
            timer.shutdownNow();
            serial.shutdown();
        });
    }

    void close() {
        stop();
        // Detach all deliveries before running any Lua cleanup. A cleanup can call
        // Task.cancel on another handle; make the entire page inactive first.
        for (Handle handle : live) {
            handle.delivery.detach();
            handle.ticket = null;
        }
        for (Handle handle : live.toArray(new Handle[0])) {
            if (handle.parent != null) continue;
            try { remove(handle); }
            catch (Exception | StackOverflowError failure) { errors.accept(failure); }
        }
    }
}
