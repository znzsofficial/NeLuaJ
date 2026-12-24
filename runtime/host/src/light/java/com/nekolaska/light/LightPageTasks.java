package com.nekolaska.light;

import com.nekolaska.async.TaskScope;
import com.nekolaska.compiler.LightTask;
import com.nekolaska.compiler.LightTaskRunner;
import com.nekolaska.host.LuaPage;
import com.nekolaska.host.LuaTaskHost;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

/**
 * Optional page bridge. Lua selects a trusted, precompiled program using
 * Task.request("light", name, ...). Within that program await("light.input")
 * reads the scalar arguments and other operations use the page's providers.
 * The page cannot supply source, VM objects, callbacks or nested light jobs.
 */
public final class LightPageTasks implements LuaPage.RequestExtension {
    private final Map<String, LightTask> programs = new HashMap<>();
    private final long timeoutMillis;

    public LightPageTasks(Map<String, LightTask> programs, long timeoutMillis) {
        if (timeoutMillis <= 0) throw new IllegalArgumentException("Expected a positive light task timeout");
        this.timeoutMillis = timeoutMillis;
        programs.forEach((name, program) -> {
            if (name == null || name.isEmpty() || name.length() > 128)
                throw new IllegalArgumentException("Expected a bounded program name");
            this.programs.put(name, Objects.requireNonNull(program));
        });
    }

    @Override public LuaTaskHost.Operations bind(TaskScope children, Executor owner, Consumer<Throwable> errors,
                                                 LuaTaskHost.Requests requests) {
        var runner = new LightTaskRunner(children, owner, errors);
        return (key, args, reply) -> {
            if (!"light".equals(key)) return requests.register(key, args, reply);
            if (args.length < 1 || args.length > 16 || !(args[0] instanceof String name)
                    || name.length() > 128 || !programs.containsKey(name))
                throw new IllegalArgumentException("Unknown light task");
            Object[] input = Arrays.copyOfRange(args, 1, args.length);
            for (Object item : input) {
                if (item != null && !(item instanceof Long) && !(item instanceof Boolean) &&
                        !(item instanceof String s && s.length() <= 65536))
                    throw new IllegalArgumentException("Light task expects nil, integer, boolean or bounded string");
            }
            var handle = runner.launch(programs.get(name), timeoutMillis, (op, values, next) -> {
                if ("light".equals(op)) throw new IllegalArgumentException("Nested light tasks are unavailable");
                if ("light.input".equals(op)) {
                    if (values.length != 0) throw new IllegalArgumentException("light.input takes no arguments");
                    next.success(input);
                    return null;
                }
                return requests.register(op, values, bridge(next));
            }, result -> {
                if (result.status == TaskScope.Status.SUCCESS) reply.success(result.value);
                else if (result.error != null) reply.failure(result.error);
            });
            return handle::cancel;
        };
    }

    // A provider may retain a stale listener. It can reach only the detachable
    // ticket, never the page, the program registry or its original input.
    private static LuaTaskHost.Reply bridge(TaskScope.Completion<Object[]> next) {
        return new LuaTaskHost.Reply() {
            @Override public void success(Object... values) { next.success(values); }
            @Override public void failure(Throwable error) { next.failure(error); }
        };
    }
}
