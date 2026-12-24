package com.nekolaska.compiler;

import com.nekolaska.async.TaskScope;
import com.nekolaska.editor.LuaLocalLowering.Dialect;
import com.nekolaska.host.LuaPage;
import com.nekolaska.language.NeLuaSource;
import com.nekolaska.language.SemanticChecks;
import org.junit.Test;

import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

public class ScopeFunctionsTest {
    private static void run(String body, Object... expected) throws Exception {
        String source = "--!nelua\n" + body;
        var result = LuaCompiler.compile("scope.lua", source, Dialect.APPLICATION);
        assertTrue(result.toString(), result instanceof LuaCompiler.Compiled);
        assertTrue(SemanticChecks.modern(source, NeLuaSource.analyze(source)).stream()
                .noneMatch(f -> f.getKind() == SemanticChecks.Kind.NAME));
        var code = ((LuaCompiler.Compiled) result).bytecode();
        var results = new LinkedBlockingQueue<TaskScope.Result<Object[]>>();
        var errors = new LinkedBlockingQueue<Throwable>();
        try (var page = new LuaPage(1, 1, errors::add,
                g -> g.set("entry", g.loadBytes(code, "@scope.lua", "b", g).arg1()),
                (key, reply) -> { reply.success(key); return null; })) {
            page.call("entry", new Object[0], 0, results::add);
            var out = results.poll(5, TimeUnit.SECONDS);
            assertNotNull(out);
            assertEquals(TaskScope.Status.SUCCESS, out.status);
            assertArrayEquals(expected, out.value);
            assertTrue(errors.toString(), errors.isEmpty());
        }
    }

    @Test public void chainedReceiversAreEvaluatedOnceAndKeepIdentity() throws Exception {
        run("""
                local trace = ""
                local item = {}
                local function make() trace ..= "M" return item end
                local value = also(apply(make(), v => do
                    trace ..= "A"
                    v.text = await("ready")
                    return false
                end), v => do trace ..= v.text end)
                return value == item, trace, let(value, function(v) return v.text, nil, false, nil end)
                """, true, "MAready", "ready", null, false, null);
    }

    @Test public void nilFalseAndZeroResultsRemainDistinct() throws Exception {
        run("""
                local called = false
                local a = apply(nil, v => do called = v == nil end)
                local b = also(false, v => true)
                return called, a, b, let(a, function(v) end)
                """, true, null, false);
    }

    @Test public void userBindingsWinAndErrorsPropagate() throws Exception {
        run("""
                local apply = x => x
                local problem = {}
                try
                    let(problem, v => error(v))
                catch(e)
                    return e == problem, apply("local")
                end
                """, true, "local");
    }

    @Test public void applicationNamesAreAvailableWithoutDirectives() {
        for (String name : new String[]{"apply", "also", "let"}) {
            assertFalse(LuaCompiler.compile("main.lua", "return " + name, Dialect.APPLICATION)
                    instanceof LuaCompiler.Failure);
            assertFalse(NeLuaSource.analyze("import 'java.util.Date' as " + name)
                    .getIssues().isEmpty());
        }
    }
}
