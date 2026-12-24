package com.nekolaska.compiler;

import com.nekolaska.editor.LuaLocalLowering.Dialect;
import com.nekolaska.language.ApplicationGraph;
import org.junit.Test;

import java.util.*;
import static com.nekolaska.compiler.ShadowPlanner.Target.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;

public class ShadowPlannerTest {
    private static final String LEAF = "local function inc(x) return x+1 end ";
    private static final String LOOP = "return function(n) local s=0 for i=1,n do s=s+inc(i) end return s end";

    private static Map<String, ShadowPlanner.Advice> plan(Map<String,String> sources, int slots, int bytes, boolean owner) {
        var graph = new ApplicationGraph(sources.keySet());
        var planner = new ShadowPlanner(graph, slots, bytes,
                owner ? AutoClassPolicy::ownerRejection : AutoClassPolicy::rejection);
        sources.forEach((path, source) -> {
            var input = Preparation.prepare(source, Dialect.APPLICATION).getInput();
            assertTrue(source, input instanceof CompilerInput.Locals);
            planner.observe(path, (CompilerInput.Locals) input, source.getBytes(UTF_8).length);
        });
        return planner.plan();
    }

    @Test public void wholeLoopGetsItsCompleteDependencyClosureBeforeTinyLeaves() {
        var sources = new LinkedHashMap<String,String>();
        sources.put("main.lua", LEAF + LOOP);
        sources.put("a.lua", LEAF + "return inc");
        sources.put("b.lua", "return function(x) return x+1 end -- 中文");
        sources.put("z.lua", "local inc=require('b') " + LOOP);
        int cost = (sources.get("z.lua") + sources.get("b.lua")).getBytes(UTF_8).length;
        var selected = plan(sources, 2, cost, false);
        assertEquals(MODULE, selected.get("z.lua").getTarget());
        assertEquals(MODULE, selected.get("b.lua").getTarget());
        assertEquals(VM, selected.get("main.lua").getTarget());
        assertEquals(VM, selected.get("a.lua").getTarget());
        var reversed = new LinkedHashMap<String,String>();
        var paths = new ArrayList<>(sources.keySet());
        Collections.reverse(paths);
        paths.forEach(path -> reversed.put(path, sources.get(path)));
        assertEquals(selected, plan(reversed, 2, cost, false));
        var shortByOne = plan(sources, 2, cost - 1, false);
        assertEquals(VM, shortByOne.get("b.lua").getTarget());
        assertEquals(VM, shortByOne.get("z.lua").getTarget());
        assertEquals(GROUP, shortByOne.get("main.lua").getTarget());
    }

    @Test public void guardedGroupRequiresActualPolicyProof() {
        var entry = Map.of("main.lua", LEAF + LOOP);
        assertEquals(GROUP, plan(entry, 1, 4096, false).get("main.lua").getTarget());
        assertEquals(VM, plan(entry, 1, 4096, true).get("main.lua").getTarget());
        assertEquals(VM, plan(entry, 0, 4096, false).get("main.lua").getTarget());
        var speculative = Map.of("main.lua", LEAF +
                "local x=1 local function f(n) return inc(n)+x end return f");
        var advice = plan(speculative, 1, 4096, false).get("main.lua");
        assertEquals(1, advice.getGroupCandidates());
        assertEquals(VM, advice.getTarget());
    }

    @Test public void cyclesAndVmDependenciesCannotDisplaceRealLoops() {
        var sources = Map.of("main.lua", LEAF + "return inc(2)",
                "a.lua", "local inc=require('b') " + LOOP,
                "b.lua", "return require('a')",
                "c.lua", "local inc=require('main') " + LOOP,
                "d.lua", "local inc=require('e') " + LOOP,
                "e.lua", "local async function f() return 0 end return f",
                "z.lua", "return function(n) while n>0 do n=n-1 end return n end");
        var plan = plan(sources, 1, 4096, false);
        sources.keySet().forEach(path -> assertEquals(path, path.equals("z.lua") ? MODULE : VM, plan.get(path).getTarget()));
    }
}
