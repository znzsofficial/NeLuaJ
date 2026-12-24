package com.nekolaska.compiler;

import org.junit.Test;
import org.luajvm.core.LuaError;
import org.luajvm.vm.LuaPlatform;

import static org.junit.Assert.*;

public class DynamicClassNumericForTest {
    private static void compare(String source) {
        BackendParity.compare("range.lua", source, BackendParity.DIRECT,
                (globals, name, code) -> new DynamicClassTest.Loader().run(globals, code));
    }

    @Test(timeout = 10000) public void integerCountsCoverUnsignedDistanceAndBothExtremes() {
        compare("""
                local min,max=0x8000000000000000,0x7fffffffffffffff
                local n,last=0,0
                for i=min,max do n+=1 last=i if n==2 then break end end
                local a,b,c=0,0,0
                for i=max-1,max do a+=1 if a>4 then break end end
                for i=min+1,min,-1 do b+=1 if b>4 then break end end
                for i=max,min,min do c+=1 if c>4 then break end end
                return n,last,a,b,c
                """);
    }

    @Test(timeout = 10000) public void limitsUseVmRoundingAndFloatCoercion() {
        compare("""
                local a,b,c,d,e=0,0,0,0,0
                for i=1,'3.9' do a+=i end
                for i=4,1.1,-1 do b+=i end
                for i='1',2,0.25 do c+=i end
                for i=4,7,-1 do d+=i end
                for i=3.0,1.5,'-0.5' do e+=i end
                return a,b,c,d,e
                """);
    }

    @Test(timeout = 10000) public void headersRunOnceAndEachIterationHasAnIndependentCell() {
        compare("""
                local n,t=0,{}
                local function arg(x) n=n*10+x return x,0 end
                for i=arg(1),arg(3),arg(1) do
                    t[i]=function() return i end
                    if i==2 then continue end
                end
                return n,t[1](),t[2](),t[3]()
                """);
    }

    @Test public void invalidControlsFailWhenExecuted() {
        var g = LuaPlatform.bareGlobals();
        try {
            for (String header : new String[]{"1,2,0", "1,2,0.0", "false,2", "1,{},1", "1,2,'no'"}) {
                String source = "for i=" + header + " do end";
                LuaError error = assertThrows(LuaError.class, () -> new DynamicClassTest.Loader().run(g, source));
                assertTrue(error.getMessage(), error.getMessage().contains("'for'"));
            }
        } finally { g.close(); }
    }
}
