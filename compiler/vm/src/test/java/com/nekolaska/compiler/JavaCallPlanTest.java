package com.nekolaska.compiler;

import com.nekolaska.editor.LuaLocalLowering.Dialect;
import org.junit.Test;

import static org.junit.Assert.*;

public class JavaCallPlanTest {
    private static final String LIST = "local xs = java.new('java.util.ArrayList', '()')\n";
    private static final String OWNER = "java/util/ArrayList";
    private static final JavaCallPlan.Hint SIZE = new JavaCallPlan.Hint(OWNER, "size", "()I");
    private static final String BUILDER = "local b=java.new('java.lang.StringBuilder','()')\n";
    private static final String TEXT_OWNER = "java/lang/StringBuilder";
    private static final JavaCallPlan.Hint LENGTH = new JavaCallPlan.Hint(TEXT_OWNER, "length", "()I");
    private static final JavaCallPlan.Hint APPEND = new JavaCallPlan.Hint(TEXT_OWNER, "append",
            "(Ljava/lang/String;)Ljava/lang/StringBuilder;");

    private static CompilerInput.Locals prepare(String source) {
        var result = Preparation.prepare(source, Dialect.APPLICATION);
        assertTrue(source + " " + result.getStatus() + " " + result.getIssue(),
                result.getInput() instanceof CompilerInput.Locals);
        return (CompilerInput.Locals) result.getInput();
    }

    private static Value.Invocation tail(CompilerInput.Locals input) {
        var body = input.getBody();
        return (Value.Invocation) ((Statement.Exit) body.get(body.size() - 1)).getValues().get(0);
    }

    private static JavaCallPlan.Hint hint(String source) {
        var input = prepare(source);
        return JavaCallPlan.analyze(input).resolve(tail(input));
    }

    private static JavaCallPlan.Dispatch dispatch(String source) {
        var input = prepare(source);
        return JavaCallPlan.analyze(input).dispatch(tail(input));
    }

    @Test public void adapterChoiceDoesNotRequireBytecodeEmission() {
        assertEquals(JavaCallPlan.Dispatch.GUARDED, dispatch(LIST + "return xs?.get(0)"));
        assertEquals(JavaCallPlan.Dispatch.COLLECTION, dispatch(LIST + "return xs:add(...)"));
        assertEquals(JavaCallPlan.Dispatch.COLLECTION, dispatch(LIST + "xs={} return xs.size()"));
        assertEquals(JavaCallPlan.Dispatch.LUA, dispatch("local f=... return f(1)"));
        assertEquals(JavaCallPlan.Dispatch.LUA, dispatch(BUILDER + "return b:append(nil)"));
    }

    @Test public void tracksReadOnlySymbolsAndDistinguishesSites() {
        String source = LIST + "local alias = xs return alias.size()";
        var input = prepare(source);
        var plan = JavaCallPlan.analyze(input);
        assertEquals(SIZE, plan.resolve(tail(input)));
        assertNull(plan.resolve(tail(prepare(source))));
        assertEquals(new JavaCallPlan.Hint(OWNER, "get", "(I)Ljava/lang/Object;"),
                hint(LIST + "return xs:get(0)"));
        assertEquals(new JavaCallPlan.Hint(OWNER, "add", "(Ljava/lang/Object;)Z"),
                hint(LIST + "return xs?.add(false)"));
        assertEquals(SIZE, hint("import \"java.util.ArrayList\"\nlocal xs=ArrayList() return xs.size()"));
        assertEquals(SIZE, hint("local T=java.bind('java.util.ArrayList') local xs=java.new(T,'()') return xs.size()"));
    }

    @Test public void declinesShadowedFactoriesWritesAndOverloads() {
        assertNull(hint("local java={}\n" + LIST + "return xs.size()"));
        assertNull(hint(LIST + "xs={} return xs.size()"));
        assertNull(hint(LIST + "local function mutate() xs={} end return xs.size()"));
        assertNull(hint(LIST + "local alias=xs alias={} return alias.size()"));
        assertNull(hint(LIST + "return xs.add(0,1)"));
        assertNull(hint(LIST + "local function pair() return 0,1 end return xs.add(pair())"));
        assertNull(hint("local xs=java.new('java.util.Vector','()') return xs.size()"));
        assertNull(hint("local xs=java.new('java.util.LinkedList','(int)',4) return xs.size()"));
        assertNull(hint("local xs=java.new('java.util.HashSet','()') return xs.get(1)"));
        assertNull(hint("local xs=java.new('java.util.ArrayList','()') return xs.peek()"));
    }

    @Test public void inheritedOperationsStillDescribeTheConcreteReceiver() {
        String list = "local xs=java.new('java.util.LinkedList','()') ";
        assertEquals(new JavaCallPlan.Hint("java/util/LinkedList", "size", "()I"),
                hint(list + "return xs.size()"));
        assertEquals(new JavaCallPlan.Hint("java/util/LinkedList", "indexOf", "(Ljava/lang/Object;)I"),
                hint(list + "return xs:indexOf('v')"));
        assertEquals(new JavaCallPlan.Hint("java/util/LinkedList", "peek", "()Ljava/lang/Object;"),
                hint(list + "return xs.peek()"));
    }

    @Test public void propagatesOnlyKnownReturnTypesThroughChainsAndAliases() {
        assertEquals(LENGTH, hint(BUILDER + "return b.append('a'):append('b').length()"));
        assertEquals(LENGTH, hint("""
                import "java.lang.StringBuilder"
                local T = StringBuilder
                local b = T()
                local text = b.toString()
                local other = b:append(text)
                return other.length()
                """));
        assertEquals(APPEND, hint(BUILDER + "local s='txt' return b.append(s)"));
        assertEquals(new JavaCallPlan.Hint(TEXT_OWNER, "toString", "()Ljava/lang/String;"),
                hint("local b=java.new(java.bind('java.lang.StringBuilder'),'(int)',16) return b.toString()"));
        assertEquals(new JavaCallPlan.Hint(OWNER, "isEmpty", "()Z"), hint(LIST + "return xs.isEmpty()"));
        assertEquals(new JavaCallPlan.Hint(OWNER, "clear", "()V"), hint(LIST + "return xs.clear()"));
    }

    @Test public void rejectsUncertainOverloadsAndUnprovenChainResults() {
        assertNull(hint(BUILDER + "return b.append(nil)"));
        assertNull(hint(BUILDER + "return b.append(42).length()"));
        assertNull(hint(BUILDER + "local s='abc' s=1 return b.append(s)"));
        assertNull(hint(BUILDER + "local s=b?.toString() return b.append(s)"));
        assertNull(hint(BUILDER + "return b.append(b.toString())"));
        assertNull(hint(BUILDER + "return b.toString().length()"));
        assertNull(hint(LIST + "return xs.get(0).size()"));
        assertNull(hint(LIST + "return xs.clear().size()"));
        assertNull(hint("local b=java.new('java.lang.StringBuilder','(int)') return b.length()"));
    }
}
