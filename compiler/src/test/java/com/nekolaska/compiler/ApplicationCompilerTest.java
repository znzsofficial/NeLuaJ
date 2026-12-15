package com.nekolaska.compiler;

import com.nekolaska.editor.LuaLocalLowering.Dialect;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.luajvm.core.LuaFunction;
import org.luajvm.core.LuaValue;
import org.luajvm.vm.LuaPlatform;

import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.*;

public class ApplicationCompilerTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void methodReceiverIsEvaluatedOnceAndCapturedByNestedLambda() {
        String source = """
                local t = {}
                function t:set(k, v)
                    self[k] = v
                    return function() return self[k] end
                end
                local hits = 0
                local function get()
                    hits += 1
                    return t
                end
                local read = get():set("n", 3)
                local i = 1
                i, t[i] = 2, read()
                t.n = 7
                return hits, read(), t[1], t[2]
                """;
        var result = LuaCompiler.compile("method.lua", source, Dialect.APPLICATION, (name, input) -> {
            var body = ((CompilerInput.Locals) input).getBody();
            var binding = (Statement.AssignList) body.get(1);
            var fn = (Value.Lambda) binding.getValues().getFirst();
            int self = source.indexOf("(k, v)");
            assertEquals(3, fn.getParameters().size());
            assertEquals(self, fn.getParameters().getFirst().intValue());
            assertTrue(fn.getCaptures().isEmpty());
            var write = (Statement.AssignList) fn.getBody().getFirst();
            var dest = (Destination.IndexSlot) write.getTargets().getFirst();
            assertEquals(self, ((Value.Read) dest.getReceiver()).getSymbol());
            var exit = (Statement.Exit) fn.getBody().getLast();
            var nested = (Value.Lambda) exit.getValues().getFirst();
            assertEquals(List.of(self, fn.getParameters().get(1)), nested.getCaptures());
            var init = (Statement.Declare) body.get(4);
            var call = (Value.Method) init.getInitializers().getFirst();
            assertTrue(call.getReceiver() instanceof Value.Apply);
            assertEquals(2, call.getArguments().size());
            return LuaVmBackend.emit(name, input);
        });
        assertTrue(result.toString(), result instanceof LuaCompiler.Compiled);
        var g = LuaPlatform.bareGlobals();
        try {
            var bytes = ((LuaCompiler.Compiled) result).bytecode();
            var fn = (LuaFunction) g.loadBytes(bytes, "@method.lua", "b", g).arg1();
            var out = g.invoke(fn, LuaValue.NONE);
            assertEquals(4, out.narg());
            assertEquals(1, out.arg1().tolong());
            assertEquals(7, out.arg(2).tolong());
            assertEquals(3, out.arg(3).tolong());
            assertTrue(out.arg(4).isnil());
        } finally { g.close(); }
        assertTrue(JvmClassBackend.compile("method.lua", source) instanceof LuaCompiler.Failure);
    }

    @Test public void suspensionSitesRespectLexicalShadowingAndResultContext() {
        String source = """
                local t = {}
                function t:await(self)
                    local await = function(k) return k end
                    return await(self)
                end
                t:await(1)
                t.await(t, 2)
                t[await("key")] = 1
                await("discard")
                return function() return (await)("open") end
                """;
        var result = LuaCompiler.compile("sites.lua", source, Dialect.APPLICATION, (name, input) -> {
            var tree = (CompilerInput.Locals) input;
            var sites = tree.getMetadata().getSuspensions();
            assertEquals(List.of(Results.ONE, Results.DISCARD, Results.OPEN),
                    sites.stream().map(Value.Await::getResults).toList());
            var bind = (Statement.AssignList) tree.getBody().get(1);
            var fn = (Value.Lambda) bind.getValues().getFirst();
            var exit = (Statement.Exit) fn.getBody().getLast();
            var call = (Value.Apply) exit.getValues().getFirst();
            assertEquals(fn.getParameters().get(1).intValue(),
                    ((Value.Read) call.getArguments().getFirst()).getSymbol());
            return LuaVmBackend.emit(name, input);
        });
        assertTrue(result.toString(), result instanceof LuaCompiler.Compiled);
    }

    @Test public void metadataIncludesNestedDependenciesAndPreservesCapturedAssignments() {
        String source = """
                local deck = {n = 0}
                function deck.read()
                    deck.n, deck.label = await("card")
                    return function() return deck.n, require "study.deck" end
                end
                return deck
                """;
        var result = LuaCompiler.compile("deck.lua", source, Dialect.APPLICATION, (name, input) -> {
            var tree = (CompilerInput.Locals) input;
            assertEquals(Set.of("study.deck"), tree.getMetadata().getImports());
            int deck = ((Statement.Declare) tree.getBody().getFirst()).getSymbols().getFirst();
            var bind = (Statement.AssignList) tree.getBody().get(1);
            assertEquals("read", ((Destination.MemberSlot) bind.getTargets().getFirst()).getName());
            var fn = (Value.Lambda) bind.getValues().getFirst();
            assertEquals(List.of(deck), fn.getCaptures());
            var assign = (Statement.AssignList) fn.getBody().getFirst();
            assertEquals(2, assign.getTargets().size());
            assertEquals(Results.OPEN, ((Value.Await) assign.getValues().getFirst()).getResults());
            return LuaVmBackend.emit(name, input);
        });
        assertTrue(result.toString(), result instanceof LuaCompiler.Compiled);
    }

    @Test public void emittedModuleRunsClosuresWithNestedExpandedStores() {
        var result = LuaCompiler.compile("counter.lua", """
                local t = {}
                local n = 1
                function t.run()
                    n += (function() local m=2 m += 4 return m end)()
                    return n, not false
                end
                local a, b = t.run()
                t.a, t.b = a, b
                return t.a, t.b, "n=" .. t.a
                """, Dialect.APPLICATION);
        var g = LuaPlatform.bareGlobals();
        try {
            var bytes = ((LuaCompiler.Compiled) result).bytecode();
            var fn = (LuaFunction) g.loadBytes(bytes, "@counter.lua", "b", g).arg1();
            var out = g.invoke(fn, LuaValue.NONE);
            assertEquals(7, out.arg1().tolong());
            assertTrue(out.arg(2).toboolean());
            assertEquals("n=7", out.arg(3).toJavaString());
        } finally { g.close(); }
    }

    @Test public void noImplicitGlobalsOrFallback() {
        for (String text : List.of("return unknown", "ui=1", "local path='a' return require(path)",
                "local r=require return r('a')", "local t={} t.x+=1,2", "local t={} t[1]+=unknown", "local _ENV={}",
                "return await()", "java = 1", "local f=await", "return self.x")) {
            var error = (LuaCompiler.Failure) LuaCompiler.compile("bad.lua", text, Dialect.APPLICATION);
            assertEquals(text, LuaCompiler.Stage.FRONTEND, error.stage());
        }
        assertTrue(JvmClassBackend.compile("bad.lua", "local t={} return t.n") instanceof LuaCompiler.Failure);
        assertTrue(LuaCompiler.compile("ok.lua", "local require=function(x) return x end return require(1)",
                Dialect.APPLICATION) instanceof LuaCompiler.Compiled);
    }

    @Test public void projectLinksBeforeWritingAndPreservesRelativePaths() throws Exception {
        var input = temp.newFolder("assets").toPath();
        var output = temp.getRoot().toPath().resolve("compiled");
        String[] args = {input.toString(), output.toString()};
        Files.writeString(input.resolve("main.lua"), "return function() return require 'study.deck' end");
        assertThrows(IOException.class, () -> ApplicationCompiler.main(args));
        assertFalse(Files.exists(output));
        Files.createDirectory(input.resolve("study"));
        Files.writeString(input.resolve("study/deck.lua"), "return {}");
        ApplicationCompiler.main(args);
        assertEquals("main.lua\nstudy/deck.lua\n", Files.readString(output.resolve("modules.list")));
        assertTrue(Files.isRegularFile(output.resolve("main.luac")));
        assertEquals(27, Files.readAllBytes(output.resolve("study/deck.luac"))[0]);
        assertFalse(Files.exists(output.resolve("study/deck.lua")));
    }
}
