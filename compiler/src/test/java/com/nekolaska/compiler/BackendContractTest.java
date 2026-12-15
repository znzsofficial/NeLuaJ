package com.nekolaska.compiler;

import com.nekolaska.editor.LuaLocalLowering.Dialect;
import org.junit.Test;

import static org.junit.Assert.*;

/** A second consumer that sees bound expressions without rendering or loading Lua. */
public class BackendContractTest {
    private record Inspected(String name) implements LuaCompiler.Artifact {}

    @Test public void shadowingAndUpdatesUseDeclarationIdentity() {
        var source = "local x=2 do local x=x x+=3*4 end return x,nil,false";
        var output = LuaCompiler.compile("ir.lua", source, Dialect.LOCAL_PLUS, (name, input) -> {
            var body = ((CompilerInput.Locals) input).getBody();
            var outer = ((Statement.Declare) body.getFirst()).getSymbols().getFirst();
            var scope = ((Statement.Scope) body.get(1)).getBody();
            var inner = (Statement.Declare) scope.getFirst();
            var id = inner.getSymbols().getFirst();
            assertNotEquals(outer, id);
            assertEquals((int) outer, ((Value.Read) inner.getInitializers().getFirst()).getSymbol());
            var store = (Statement.Store) scope.get(1);
            assertEquals((int) id, store.getSymbol());
            var sum = (Value.Binary) store.getValue();
            assertEquals("+", sum.getOperation());
            assertEquals((int) id, ((Value.Read) sum.getLeft()).getSymbol());
            var multiply = (Value.Binary) sum.getRight();
            assertEquals("*", multiply.getOperation());
            assertEquals(ValueKind.INTEGER, multiply.getLeft().getKind());
            assertEquals(ValueKind.DYNAMIC, sum.getKind());
            assertEquals("x+=3*4", source.substring(store.getSpan().getStart(), store.getSpan().getEnd()));
            var values = ((Statement.Exit) body.getLast()).getValues();
            assertEquals((int) outer, ((Value.Read) values.getFirst()).getSymbol());
            assertEquals(ValueKind.NIL, values.get(1).getKind());
            assertEquals(ValueKind.BOOLEAN, values.get(2).getKind());
            return new Inspected(name);
        });
        assertEquals(new Inspected("ir.lua"), output);
    }

    @Test public void capturePropagationAndCallArityAreExplicitBeforeRendering() {
        String source = """
                local shared = 0
                local function make(x)
                    local function f(y)
                        if y > 0 then shared += x return f(y-1) end
                        return shared,nil
                    end
                    return f
                end
                local run = make(1)
                run(2)
                return (run(0)),run(run(0),run(0))
                """;
        var result = LuaCompiler.compile("nested.lua", source, Dialect.LOCAL_PLUS, (name, input) -> {
            var body = ((CompilerInput.Locals) input).getBody();
            var shared = ((Statement.Declare) body.getFirst()).getSymbols().getFirst();
            var make = (Statement.LocalFunction) body.get(1);
            var f = (Statement.LocalFunction) make.getBody().getFirst();
            assertEquals(java.util.List.of(shared), make.getCaptures());
            assertEquals(java.util.List.of(shared, make.getParameters().getFirst(), f.getSymbol()), f.getCaptures());
            var choice = (Statement.Choose) f.getBody().getFirst();
            var arm = choice.getArms().getFirst();
            assertEquals(">", ((Value.Binary) arm.getTest()).getOperation());
            assertEquals((int) shared, ((Statement.Store) arm.getBody().getFirst()).getSymbol());
            assertEquals(Results.DISCARD, ((Statement.Effect) body.get(3)).getCall().getResults());
            var values = ((Statement.Exit) body.getLast()).getValues();
            assertEquals(Results.ONE, ((Value.Apply) values.getFirst()).getResults());
            var outer = (Value.Apply) values.getLast();
            assertEquals(Results.OPEN, outer.getResults());
            assertEquals(Results.ONE, ((Value.Apply) outer.getArguments().getFirst()).getResults());
            assertEquals(Results.OPEN, ((Value.Apply) outer.getArguments().getLast()).getResults());
            return new Inspected(name);
        });
        assertEquals(new Inspected("nested.lua"), result);
    }

    @Test public void unsupportedControlFlowFailsAtItsOwnBoundary() {
        for (String source : new String[]{
                "local function f(...) return 1 end", "function f() end",
                "local function f() return outside end", "local function f(x) end return x",
                "if true then local n=1 end return n", "if true return 1 end",
                "while false return 1 end", "local x=1 if x != 0 then x += 1 end"}) {
            var result = (LuaCompiler.Failure) LuaCompiler.compile("bad.lua", source, Dialect.LOCAL_PLUS);
            assertEquals(source, LuaCompiler.Stage.FRONTEND, result.stage());
        }
        for (String source : new String[]{
                "local a=1 local function f() return a end return f",
                "if true then return 1 end", "while false do return 1 end"}) {
            var result = (LuaCompiler.Failure) JvmClassBackend.compile("vm.lua", source);
            assertEquals(source, LuaCompiler.Stage.TARGET, result.stage());
        }
    }

    @Test public void invalidBindingsNeverReachTargetAndStandardTextStaysOpaque() {
        LuaCompiler.Backend onlyStandard = (name, input) -> {
            assertTrue(input instanceof CompilerInput.Standard);
            return new Inspected(name);
        };
        var result = LuaCompiler.compile("a", "x+=1", Dialect.LOCAL_PLUS, onlyStandard);
        assertEquals(LuaCompiler.Stage.FRONTEND, ((LuaCompiler.Failure) result).stage());
        assertEquals(new Inspected("b"), LuaCompiler.compile("b", "return 1", Dialect.STANDARD, onlyStandard));
    }
}
