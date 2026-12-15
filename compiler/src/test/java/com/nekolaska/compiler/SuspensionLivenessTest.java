package com.nekolaska.compiler;

import com.nekolaska.editor.LuaLocalLowering.Dialect;
import org.junit.Test;
import java.util.List;

import static org.junit.Assert.*;

public class SuspensionLivenessTest {
    @Test public void manySitesWithLargeLiveSetsAreBounded() {
        var names = new java.util.StringJoiner(",");
        for (int i = 0; i < 150; i++) names.add("v" + i);
        String source = "local " + names + "\n" + "await('x')\n".repeat(900) + "return " + names;
        assertEquals("LIMIT", Preparation.prepare(source, Dialect.APPLICATION).getStatus().name());
    }

    private static ProgramMetadata metadata(String source) {
        var result = Preparation.prepare(source, Dialect.APPLICATION);
        assertTrue(result.getStatus().toString(), result.getInput() instanceof CompilerInput.Locals);
        return ((CompilerInput.Locals) result.getInput()).getMetadata();
    }

    @Test public void cleanupSlotsAndExceptionalContinuationSurviveReturnAwait() {
        String source = """
                --!nelua
                local backup, log = 17, {}
                do
                    defer do log.last = 1 end
                    try
                        return await("read")
                    catch(err)
                        return backup, err
                    finally
                        log.last = 2
                    end
                end
                await("after")
                """;
        var meta = metadata(source);
        assertTrue(meta.isCaptured(source.indexOf("log")));
        var first = meta.getLiveAcross().getFirst();
        assertEquals(List.of(source.indexOf("backup")), first.getLocals());
        assertEquals(2, first.getTemporaryCount());
        assertEquals(0, meta.getLiveAcross().getLast().getTemporaryCount());
    }

    @Test public void nestedFunctionHasIndependentCleanupAndCatchState() {
        String source = """
                --!nelua
                local fallback = 0
                try
                    local function read() return await("read") end
                    return read()
                catch
                    return fallback
                finally
                    require("cleanup")
                end
                """;
        var meta = metadata(source);
        assertTrue(meta.getImports().contains("cleanup"));
        var inside = meta.getLiveAcross().getFirst();
        assertTrue(inside.getLocals().isEmpty());
        assertEquals(0, inside.getTemporaryCount());
    }

    @Test public void argumentsAreConsumedAndNestedAwaitsRespectEvaluationOrder() {
        String source = """
                local key, payload, after = 'k', 7, 10
                local n = await('store.put', key, await('read'), payload)
                return n + after
                """;
        var meta = metadata(source);
        var inner = meta.getLiveAcross().getFirst();
        var outer = meta.getLiveAcross().getLast();
        assertEquals(2, meta.getLiveAcross().size());
        assertEquals(4, meta.getSuspensions().getLast().getArguments().size());
        assertEquals(source.indexOf("await('read'"), inner.getOffset());
        assertEquals(List.of(source.indexOf("payload"), source.indexOf("after")), inner.getLocals());
        assertTrue(inner.getPendingValues());
        assertEquals(source.indexOf("await('store.put'"), outer.getOffset());
        assertEquals(List.of(source.indexOf("after")), outer.getLocals());
        assertFalse(outer.getPendingValues());
    }

    @Test public void branchJoinKillsOverwrittenLocalsAndKeepsShadowedBindingsDistinct() {
        String source = """
                local x, y, old = 1, 2, 3
                if await('test') then
                    local x = 5
                    await('yes')
                    return x
                else
                    old = 0
                    await('no')
                    y = 4
                end
                return x + y + old
                """;
        var sites = metadata(source).getLiveAcross();
        assertEquals(List.of(source.indexOf("x,")), sites.get(0).getLocals());
        assertEquals(List.of(source.indexOf("x =")), sites.get(1).getLocals());
        assertEquals(List.of(source.indexOf("x,"), source.indexOf("old")), sites.get(2).getLocals());
    }

    @Test public void loopBackEdgeCarriesOnlyBindingsRequiredInAnotherIterationOrAtExit() {
        String source = """
                local i, step, finalValue = 0, 2, 3
                while i < 9 do
                    local tmp = step
                    i = i + tmp
                    await('tick')
                end
                return finalValue
                """;
        assertEquals(List.of(source.indexOf("i,"), source.indexOf("step"), source.indexOf("finalValue")),
                metadata(source).getLiveAcross().getFirst().getLocals());
    }

    @Test public void sharedCellIdentitySurvivesWritesAndFunctionBoundaries() {
        String source = """
                local cell, other = 0, 1
                local function f(arg)
                    await('inside')
                    cell = arg
                end
                await('outside')
                f(other)
                return cell
                """;
        var sites = metadata(source).getLiveAcross();
        assertEquals(List.of(source.indexOf("arg")), sites.getFirst().getLocals());
        assertEquals(List.of(source.indexOf("cell")), sites.getFirst().getCells());
        assertEquals(List.of(source.indexOf("other"), source.indexOf("f(")), sites.getLast().getLocals());
        assertEquals(List.of(source.indexOf("cell")), sites.getLast().getCells());
    }

    @Test public void evaluatedDestinationAndMethodReceiverNeedTemporariesNotRepeatedReads() {
        String source = """
                local t, k, n = {}, 'key', 1
                t[k] = java.call(await('read'), n)
                return t:apply(await('final'))
                """;
        var sites = metadata(source).getLiveAcross();
        assertEquals(List.of(source.indexOf("t,"), source.indexOf("n =")), sites.getFirst().getLocals());
        assertTrue(sites.getFirst().getPendingValues());
        assertTrue(sites.getLast().getLocals().isEmpty());
        assertTrue(sites.getLast().getPendingValues());
        assertEquals(3, sites.getFirst().getTemporaryCount()); // t, k, java.call
        assertEquals(2, sites.getLast().getTemporaryCount()); // apply, t
    }

    @Test public void resumeStatesAreLocalToFunctionsAndReuseStorage() {
        String source = """
                local n = 0
                local function f(a)
                    n = a + await('one')
                    return n, await('tail')
                end
                await('pause')
                return f(n)
                """;
        var plans = metadata(source).getFrames();
        assertEquals(2, plans.size());
        var inner = plans.getFirst();
        assertEquals(source.indexOf("f("), inner.getFunctionOffset());
        assertEquals(2, inner.getCapacity());
        var first = inner.getStates().getFirst();
        assertEquals(1, first.getId());
        assertEquals(Results.ONE, first.getResults());
        assertEquals(0, first.getCellStart());
        assertEquals(1, first.getTemporaryStart());
        assertEquals(1, first.getLive().getTemporaryCount());
        var second = inner.getStates().getLast();
        assertEquals(2, second.getId());
        assertEquals(1, second.getWidth());
        assertEquals(Results.OPEN, second.getResults());
        var chunk = plans.getLast();
        assertEquals(-1, chunk.getFunctionOffset());
        assertEquals(1, chunk.getStates().getFirst().getId());
        assertEquals(Results.DISCARD, chunk.getStates().getFirst().getResults());
    }

    @Test public void pendingStackAccountsForShortCircuitAndPartialAssignments() {
        String source = """
                local t, u = {}, {}
                t.a, u[await('key')] = 2, t:put(1, await('value'))
                return true and await('x') or await('y')
                """;
        var sites = metadata(source).getLiveAcross();
        assertEquals(List.of(2, 7, 0, 0), sites.stream().map(SuspensionLive::getTemporaryCount).toList());
    }
}
