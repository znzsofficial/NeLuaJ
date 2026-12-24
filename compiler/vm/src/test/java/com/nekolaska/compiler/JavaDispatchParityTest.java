package com.nekolaska.compiler;

import org.junit.Test;
import org.luajvm.bind.Coercion;
import org.luajvm.core.Globals;
import org.luajvm.core.LuaError;
import org.luajvm.core.LuaTable;
import org.luajvm.vm.LuaPlatform;

import java.util.ArrayList;
import java.util.function.Consumer;

import static org.junit.Assert.*;

public class JavaDispatchParityTest {
    private static final String NAME = "mixed.lua";
    private static final BackendParity.Target JVM = (g, name, source) -> new DynamicClassTest.Loader().run(g, source);

    // Keep the constructor visible to the planner while changing its result at runtime.
    private static void factory(Globals g) {
        g.execute("java = {new = function() return java.target end, calls = 0}");
    }

    private static void list(Globals g) {
        factory(g);
        g.runGuarded(() -> g.get("java").set("target", Coercion.toLua(g, new ArrayList<>())));
    }

    private static void compare(String source, Consumer<Globals> setup) {
        BackendParity.compareWithHost(NAME, "--!nelua\n" + source, setup, BackendParity.DIRECT, JVM);
    }

    @Test public void guardedLookupPrecedesArgumentMutationAndNextCallSeesReplacement() {
        compare("""
                local xs = java.new('java.util.ArrayList', '()')
                local function replace()
                    java.trace = java.trace .. 'A'
                    xs.add = function(...) return 'new', ... end
                    return 17, 99
                end
                local same, value = xs:add((replace()))
                return java.trace, same, value, xs?.add(false)
                """, g -> {
            factory(g);
            g.runGuarded(() -> {
                var target = new LuaTable();
                target.setmetatable(g.execute("""
                        java.trace = ''
                        return {__index = function(t, key)
                            java.trace = java.trace .. key
                            return function(self, v)
                                java.trace = java.trace .. 'C'
                                return self == t, v
                            end
                        end}
                        """).arg1());
                g.get("java").set("target", target);
            });
        });
    }

    @Test public void nilFactorySkipsGuardedSafeArgumentsAndReturnsOneNil() {
        compare("""
                local xs = java.new('java.util.ArrayList', '()')
                local function bump() java.calls = java.calls + 1 return 1 end
                xs?.add((bump()))
                return java.calls, xs?.get(0)
                """, JavaDispatchParityTest::factory);
    }

    @Test public void openTailSelectsIndexedAddWhileParenthesesSelectSingleValueAdd() {
        compare("""
                local xs = java.new('java.util.ArrayList', '()')
                local function pair() java.calls = java.calls + 1 return 0, false end
                local added = xs:add((pair()))
                xs?.add(pair())
                xs:add(pair())
                return java.calls, added, xs.size(), xs:get(0), xs?.get(1), xs.get(2)
                """, JavaDispatchParityTest::list);
    }

    @Test public void replacedSafeMemberPreservesOpenArgumentsAndTrailingNilResults() {
        compare("""
                local xs = java.new('java.util.ArrayList', '()')
                xs.add = function(...) return 'called', ... end
                local function first() java.calls = java.calls + 1 return 'first', 99 end
                local function tail() return java.calls, false, nil, 7, nil end
                return xs?.add(first(), tail())
                """, g -> {
            factory(g);
            g.execute("java.target = {}");
        });
    }

    @Test public void lookupFailureSkipsArgumentsAndJavaFailureKeepsCallLine() {
        String source = """
                local xs = java.new('java.util.ArrayList', '()')
                local function index()
                    java.calls = java.calls + 1
                    return 9
                end
                return xs:get((index()))
                """;
        for (var backend : new BackendParity.Target[]{BackendParity.DIRECT, JVM}) {
            for (boolean present : new boolean[]{false, true}) {
                var g = LuaPlatform.bareGlobals();
                try {
                    if (present) list(g); else factory(g);
                    var failure = assertThrows(LuaError.class, () -> backend.run(g, NAME, source));
                    // The VM records bare bridge failures on the throw stack. The host
                    // resolves that stack before displaying an uncaught diagnostic.
                    if (backend == BackendParity.DIRECT) failure.locateUncaught();
                    String message = failure.getMessage();
                    assertTrue(message, message.contains("mixed.lua:6:"));
                    assertTrue(message, message.contains(present ? "IndexOutOfBounds" : "nil"));
                    assertEquals(present ? 1 : 0, g.execute("return java.calls").arg1().tolong());
                } finally { g.close(); }
            }
        }
    }
}
