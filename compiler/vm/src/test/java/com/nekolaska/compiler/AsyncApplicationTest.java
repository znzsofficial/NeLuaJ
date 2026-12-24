package com.nekolaska.compiler;

import com.nekolaska.async.TaskScope;
import com.nekolaska.editor.LuaLocalLowering.Dialect;
import com.nekolaska.host.LuaPage;
import com.nekolaska.host.LuaTaskHost;
import org.junit.Test;

import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

/** Exercise the compiled task protocol on a page with just one active slot. */
public class AsyncApplicationTest {
    @Test public void directClosuresResumeThroughBothHostProtocols() throws Exception {
        var result = DirectVmBackend.compile("async.lua", """
                --!nelua
                local n=0
                local async function load(id)
                    n+=1
                    local data,reason=await("lookup",id)
                    return data,reason,n
                end
                local task=load(7)
                if n~=0 then return false end
                return await task
                """);
        try (var run = new Run(result, null)) {
            var request = run.request("lookup");
            assertArrayEquals(new Object[]{7L}, request.args);
            request.reply.success(null, "offline");
            run.expect(TaskScope.Status.SUCCESS, null, "offline", 1L);
        }
    }

    @Test public void everyHostShortcutIsColdAndKeepsTheRequestKeyAndResults() throws Exception {
        for (var item : com.nekolaska.language.TaskApi.values()) {
            if (item.getNativeOnly() || "Task".equals(item.getNamespace())) continue;
            String name = item.getNamespace() + "." + item.getMember();
            String arguments = switch (name) {
                case "http.request" -> "{endpoint='arg'}";
                case "appfile.write", "appfile.writeBytes" -> "'arg','abc'";
                default -> "'arg'";
            };
            try (var run = new Run("local pending = " + name + "(" + arguments + ")\nreturn await pending")) {
                var request = run.request(name);
                Object[] expected = switch (name) {
                    case "http.request" -> new Object[]{new com.nekolaska.http.HttpOptions(
                            "arg", "GET", java.util.Map.of(), java.util.Map.of(), null)};
                    case "appfile.write" -> new Object[]{"arg", "abc"};
                    case "appfile.writeBytes" -> new Object[]{"arg", new byte[]{97,98,99}};
                    default -> new Object[]{"arg"};
                };
                assertArrayEquals(name, expected, request.args);
                request.reply.success(null, "cancelled");
                run.expect(TaskScope.Status.SUCCESS, null, "cancelled");
            }
        }
    }
    @Test public void asyncArrowsStayColdAndForwardOpenResults() throws Exception {
        try (var run = new Run("""
                local state = "before"
                local identity = async => async
                local request = async x => await Task.request(x, state)
                local fetch = async (key: String = "load") => do
                    return await request(identity(key))
                end
                local pending = fetch()
                state = "after"
                return await pending
                """)) {
            var request = run.request("load");
            assertArrayEquals(new Object[]{"after"}, request.args);
            request.reply.success(false, "body", null);
            run.expect(TaskScope.Status.SUCCESS, false, "body", null);
        }
    }

    @Test public void nestedAsyncArrowsCloseInExpressionOrder() throws Exception {
        try (var run = new Run("""
                local bind = async x => async y => x + y
                local plus = await bind(40)
                return await plus(2)
                """)) {
            run.expect(TaskScope.Status.SUCCESS, 42L);
        }
    }

    private record Request(String key, Object[] args, LuaTaskHost.Reply reply, AtomicInteger releases) {}

    private static final class Run implements AutoCloseable {
        final LinkedBlockingQueue<Request> requests = new LinkedBlockingQueue<>();
        final LinkedBlockingQueue<Throwable> errors = new LinkedBlockingQueue<>();
        final LinkedBlockingQueue<TaskScope.Result<Object[]>> results = new LinkedBlockingQueue<>();
        final LuaPage page;
        final TaskScope.Handle handle;

        Run(String body) { this(body, null); }

        Run(String body, LuaTaskHost.Operations operations) {
            this(LuaCompiler.compile("async.lua", "--!nelua\n" + body, Dialect.APPLICATION), operations);
        }

        Run(LuaCompiler.Result result, LuaTaskHost.Operations operations) {
            assertTrue(result.toString(), result instanceof LuaCompiler.Compiled);
            var bytes = ((LuaCompiler.Compiled) result).bytecode();
            LuaTaskHost.Operations ops = (key, args, reply) -> {
                var releases = new AtomicInteger();
                requests.add(new Request(key, args, reply, releases));
                return releases::incrementAndGet;
            };
            page = new LuaPage(1, 1, errors::add,
                    g -> g.set("entry", g.loadBytes(bytes, "@async.lua", "b", g).arg1()),
                    operations == null ? ops : operations);
            handle = page.call("entry", new Object[0], 0, results::add);
        }

        Request request(String key) throws InterruptedException {
            var request = requests.poll(5, TimeUnit.SECONDS);
            assertNotNull("missing request " + key, request);
            assertEquals(key, request.key);
            return request;
        }

        void expect(TaskScope.Status status, Object... values) throws InterruptedException {
            var result = results.poll(5, TimeUnit.SECONDS);
            assertNotNull(result);
            assertEquals(String.valueOf(result.error), status, result.status);
            if (status == TaskScope.Status.SUCCESS) assertArrayEquals(values, result.value);
            assertTrue(requests.toString(), requests.isEmpty());
            assertTrue(errors.toString(), errors.isEmpty());
        }

        @Override public void close() { page.close(); }
    }

    @Test public void coldTaskPreservesClosureIdentityArgumentsAndOpenResults() throws Exception {
        try (var run = new Run("""
                local state = {value = "old"}
                local async function load(item, snapshot)
                    defer do item.value = "done" end
                    local first, second = await("fetch", snapshot, item.value)
                    return item, first, second, nil
                end
                local task = load(state, state.value)
                state.value = "new"
                local item, first, second, last = await task
                return item == state, state.value, first, second, last
                """)) {
            var fetch = run.request("fetch");
            assertArrayEquals(new Object[]{"old", "new"}, fetch.args);
            fetch.reply.success(false, "body");
            run.expect(TaskScope.Status.SUCCESS, true, "done", false, "body", null);
            assertEquals(1, fetch.releases.get());
        }
    }

    @Test public void repeatedAwaitDoesNotReplaySideEffects() throws Exception {
        try (var run = new Run("""
                local trace = ""
                local async function once()
                    trace ..= "A"
                    return true
                end
                local pending = once()
                local value = await pending
                try
                    return await pending
                catch(e)
                    return value, trace
                end
                """)) {
            run.expect(TaskScope.Status.SUCCESS, true, "A");
        }
    }

    @Test public void recursiveAsyncDeclarationBindsItsOwnTaskFactory() throws Exception {
        try (var run = new Run("""
                local async function descend(n)
                    if n == 0 then return "bottom", nil, false end
                    return await descend(n - 1)
                end
                return await descend(3)
                """)) {
            run.expect(TaskScope.Status.SUCCESS, "bottom", null, false);
        }
    }

    @Test public void cleanupCannotSuspendViaPrefixAwait() {
        for (String body : new String[] {
                "defer do local x = await Task.request('x') end",
                "try return 1 finally local x = await Task.request('x') end"
        }) {
            var result = LuaCompiler.compile("async.lua", "--!nelua\n" + body, Dialect.APPLICATION);
            assertTrue(body, result instanceof LuaCompiler.Failure);
        }
    }

    @Test public void requestFailureUnwindsBeforeCatchAndAllowsRetry() throws Exception {
        try (var run = new Run("""
                local trace = ""
                local async function load()
                    defer do trace ..= "D" end
                    return await Task.request("network")
                end
                local function recover()
                    try
                        return await load()
                    catch(e)
                        trace ..= "C"
                        return await load()
                    finally
                        trace ..= "F"
                    end
                end
                local a,b = recover()
                return trace,a,b
                """)) {
            var first = run.request("network");
            first.reply.failure(new IllegalStateException("offline"));
            var retry = run.request("network");
            first.reply.success("stale");
            retry.reply.success("ok", false);
            run.expect(TaskScope.Status.SUCCESS, "DCDF", "ok", false);
            assertEquals(1, first.releases.get());
            assertEquals(1, retry.releases.get());
        }
    }

    @Test public void allSubscribesBeforeAnyReplyAndKeepsInputOrder() throws Exception {
        try (var run = new Run("""
                return await Task.all(Task.request("left"), Task.request("right"))
                """)) {
            var left = run.request("left");
            var right = run.request("right");
            right.reply.success(false, "ignored");
            right.reply.success("duplicate");
            left.reply.success("first", "ignored");
            run.expect(TaskScope.Status.SUCCESS, "first", false);
            assertEquals(1, left.releases.get());
            assertEquals(1, right.releases.get());
        }
    }

    @Test public void groupFailureDetachesSiblingsBeforeRecovery() throws Exception {
        try (var run = new Run("""
                try
                    return await Task.all(Task.request("left"), Task.request("right"))
                catch(e)
                    return await Task.request("retry")
                end
                """)) {
            var left = run.request("left");
            var right = run.request("right");
            right.reply.failure(new IllegalStateException("offline"));
            var retry = run.request("retry");
            assertEquals(1, left.releases.get());
            assertEquals(1, right.releases.get());
            left.reply.success("stale");
            retry.reply.success(false, null, "ok");
            run.expect(TaskScope.Status.SUCCESS, false, null, "ok");
        }
    }

    @Test public void invalidBatchLeavesInputsAvailableAndCreatesNoRequests() throws Exception {
        try (var run = new Run("""
                local item = Task.request("single")
                try
                    return await Task.all(item, item)
                catch(e)
                    return await item
                end
                """)) {
            run.request("single").reply.success("used once");
            run.expect(TaskScope.Status.SUCCESS, "used once");
        }
    }

    @Test public void registrationFailureReleasesPriorRequestsAndSkipsRemainingOnes() throws Exception {
        var registrations = new LinkedBlockingQueue<String>();
        var releases = new AtomicInteger();
        try (var run = new Run("""
                try
                    return await Task.all(Task.request("started"), Task.request("bad"), Task.request("skip"))
                catch(e)
                    return await Task.request("recovered")
                end
                """, (key, args, reply) -> {
            registrations.add(key);
            if (key.equals("bad")) throw new IllegalStateException("offline");
            if (key.equals("recovered")) reply.success("ok", null);
            return releases::incrementAndGet;
        })) {
            run.expect(TaskScope.Status.SUCCESS, "ok", null);
            assertArrayEquals(new Object[]{"started", "bad", "recovered"}, registrations.toArray());
            assertEquals(2, releases.get());
        }
    }

    @Test public void defaultParametersAndAnonymousTasksRunUnderTheSameOwner() throws Exception {
        try (var run = new Run("""
                local M = {}
                async function M.value(x: Int = 41): Int return x + 1 end
                local call = async function() return await M.value() end
                local answer: Int = await call()
                return $"value={answer}"
                """)) {
            run.expect(TaskScope.Status.SUCCESS, "value=42");
        }
    }

    @Test public void timerAndTimeoutReleaseWholeGroupBeforeCatch() throws Exception {
        try (var run = new Run("""
                Task.ensureActive()
                await Task.delay(0)
                try
                    return await Task.timeout(40, Task.all(Task.request("stuck"), Task.delay(30000)))
                catch(e)
                    return e.kind, e.message, tostring(e)
                end
                """)) {
            var pending = run.request("stuck");
            run.expect(TaskScope.Status.SUCCESS, "Timeout", "Request timed out", "Request timed out");
            assertEquals(1, pending.releases.get());
            pending.reply.success("too late");
        }
    }

    @Test public void legacyAliasUsesBackgroundSchedulingAndRespectsLocalShadowing() throws Exception {
        try (var run = new Run("""
                local input = {value = 7}
                xTask(function() return false,nil,input.value end, function(a,b,c) await("callback",a,b,c) end, 'io')
                input.value = 99
                """)) {
            var request = run.request("callback");
            assertArrayEquals(new Object[]{false, null, 7L}, request.args);
            request.reply.success();
            run.expect(TaskScope.Status.SUCCESS);
        }
        try (var run = new Run("""
                local rejected = false
                try xTask(function() end, nil, 'invalid') catch(e) rejected = true end
                local function xTask() return 9 end
                return rejected, xTask()
                """)) {
            run.expect(TaskScope.Status.SUCCESS, true, 9L);
        }
    }

    @Test public void cooperativeLegacyCallsKeepArgumentAndResultConventions() throws Exception {
        String setup = """
                local task, xTask = Task.compat("page")
                local function receive(a,b,c)
                    await("callback",a,b,c)
                end
                """;
        for (String call : new String[]{
                "task(0, false, nil, 7, receive)",
                "task(function(a,b,c) return a,b,c end, false, nil, 7, receive)",
                "xTask(function() return false,nil,7 end, receive, 'io')",
                "xTask {task = function() return false,nil,7 end, callback = receive}"
        }) {
            try (var run = new Run(setup + call)) {
                var request = run.request("callback");
                assertArrayEquals(call, new Object[]{false, null, call.contains("{") ? null : 7L}, request.args);
                request.reply.success();
                run.expect(TaskScope.Status.SUCCESS);
            }
        }
    }

    @Test public void migrationIsExplicitAndQueuedLegacyJobsCanBeCancelled() throws Exception {
        try (var run = new Run("""
                local ok = false
                try Task.compat() catch(e) ok = true end
                local task, xTask = Task.compat("page")
                local job = xTask(function() await("never") end)
                return ok, job.isActive(), job.cancel(), job.isGc()
                """)) {
            run.expect(TaskScope.Status.SUCCESS, true, true, true, true);
        }
    }

    @Test public void cancellationReleasesEveryRequestAndIgnoresLateReplies() throws Exception {
        try (var run = new Run("""
                local async function load()
                    try
                        return await Task.all(Task.request("a"), Task.request("b"))
                    catch(e)
                        return await("unexpected")
                    end
                end
                return await load()
                """)) {
            var a = run.request("a");
            var b = run.request("b");
            assertTrue(run.handle.cancel());
            run.expect(TaskScope.Status.CANCELLED);
            a.reply.success("late");
            b.reply.failure(new IllegalStateException("late"));
            run.page.launch("check.lua", "return true", 0, run.results::add);
            run.expect(TaskScope.Status.SUCCESS, true);
            assertEquals(1, a.releases.get());
            assertEquals(1, b.releases.get());
        }
    }
}
