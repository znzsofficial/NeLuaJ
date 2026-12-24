package com.nekolaska.compiler;

import com.nekolaska.editor.LuaLocalLowering.Dialect;
import org.junit.Test;

import static org.junit.Assert.*;

public class ProgramMetadataCaptureTest {
    private static ProgramMetadata metadata(String source) {
        var result = Preparation.prepare(source, Dialect.APPLICATION);
        assertTrue(source + ": " + result.getStatus() + " " + result.getIssue(),
                result.getInput() instanceof CompilerInput.Locals);
        return ((CompilerInput.Locals) result.getInput()).getMetadata();
    }

    private static void shared(ProgramMetadata data, int declaration) {
        assertTrue(data.isCaptured(declaration));
        assertTrue(data.isRebound(declaration));
        assertFalse(data.isReadOnlyCapture(declaration));
    }

    @Test public void nestedForwardingAndShadowedBindingUseDifferentSymbols() {
        String source = """
                -- 🐈
                local base, unused = 1, 2
                local function make()
                    return function() return base end
                end
                do
                    local base = 7
                    local function inc() base += 1 end
                    inc()
                end
                return make()
                """;
        var data = metadata(source);
        int outer = source.indexOf("base");
        assertTrue(data.isReadOnlyCapture(outer));
        assertFalse(data.isRebound(outer));
        shared(data, source.indexOf("base = 7"));
        assertFalse(data.isReadOnlyCapture(source.indexOf("unused")));
        assertFalse(data.isReadOnlyCapture(source.lastIndexOf("base")));
    }

    @Test public void storesInAnyClosureInvalidateEarlierCaptures() {
        for (var update : new String[]{
                "target = 0",
                "target, other = other, target",
                "if false then target += 1 end",
                "local function sink() return function() target = other end end",
                "function target() return 42 end",
                "defer do target = 1 end",
                "try target = 0 catch(err) target = err end",
                "try other = 0 finally target = other end",
                "local t = {write = function() target = 1 end}",
                "local t = {} t[function() target = 1 end] = true"
        }) {
            String source = "local target, other = 1, 2\nlocal read = function() return target end\n"
                    + update + "\nreturn read";
            shared(metadata(source), source.indexOf("target"));
        }
    }

    @Test public void objectMutationDoesNotRebindTheReference() {
        String source = """
                local data = {count=0}
                local function change(key)
                    data.count += 1
                    data[key] = 2
                end
                return change
                """;
        var facts = metadata(source);
        assertTrue(facts.isReadOnlyCapture(source.indexOf("data")));
        assertFalse(facts.isRebound(source.indexOf("data")));
    }

    @Test public void recursiveSelfNeedsCellEvenIfNeverReassigned() {
        for (var body : new String[]{"return recur", "return function() return recur end"}) {
            String source = "local function recur() " + body + " end return recur";
            int symbol = source.indexOf("recur");
            var facts = metadata(source);
            assertTrue(facts.isCaptured(symbol));
            assertFalse(facts.isRebound(symbol));
            assertFalse(facts.isReadOnlyCapture(symbol));
        }
    }

    @Test public void defaultsAndLoopControlsAreConservative() {
        String source = """
                local function outer(stable, optional = 1)
                    for index = 1, 2 do
                        local copy = index
                        local f = function() return index, copy, stable, optional end
                    end
                    for key, item in pairs({}) do
                        local g = function() return key, item end
                    end
                end
                return outer
                """;
        var facts = metadata(source);
        for (String binding : new String[]{"optional", "index", "key", "item"})
            shared(facts, source.indexOf(binding));
        assertTrue(facts.isReadOnlyCapture(source.indexOf("stable")));
        assertTrue(facts.isReadOnlyCapture(source.indexOf("copy")));
    }
}
