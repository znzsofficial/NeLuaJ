package org.luajvm.bind;

import org.junit.Test;
import org.luajvm.vm.LuaPlatform;

import static org.junit.Assert.*;

public class JavaGetterTest {
    public static final class Target {
        public String title = "field";
        public String getTitle() { return "getter"; }
        public String label() { return "method"; }
        public String getLabel() { return "hidden"; }
        public boolean getEnabled() { return false; }
        public boolean isEnabled() { return true; }
        public boolean isReady() { return true; }
        public String getURL() { return "url"; }
        private int reads;
        public CharSequence getText() { return new StringBuilder("read").append(++reads); }
        public boolean getChecked(int index) { return false; }
        public boolean isChecked() { return true; }
    }

    @Test public void propertyAndMemberLookupsKeepSeparatePrioritiesAndCacheOnlyTheGetter() {
        var g = LuaPlatform.standardGlobals();
        try {
            var target = new JavaObject(new Target());
            g.set("t", target);
            g.set("other", new JavaObject(new Target()));
            g.execute("""
                    for i = 1, 2 do
                        assert(t.title == 'field' and t.label() == 'method')
                        assert(t.enabled == false and t.ready == true)
                        assert(t.uRL == 'url' and t.URL == 'url')
                        assert(t.text == 'read' .. i)
                        assert(t[''] == nil)
                    end
                    assert(other.text == 'read1')
                    """);
            g.runGuarded(() -> {
                assertEquals("getter", target.getJavaMethod("title").toJavaString());
                assertEquals("field", target.get("title").toJavaString());
                assertSame(target.getJavaMethod("label"), target.get("label"));
                assertSame(Target.class, target.get("class").checkuserdata());
            });
        } finally { g.close(); }
    }

    @Test public void parameterizedGetShadowsIsEvenAfterFailedInvocation() {
        var g = LuaPlatform.standardGlobals();
        try {
            g.runGuarded(() -> {
                var target = new JavaObject(new Target());
                for (int i = 0; i < 2; i++) {
                    try {
                        target.get("checked");
                        fail("getChecked(int) requires an argument");
                    } catch (IllegalArgumentException expected) {
                        assertTrue(expected.getMessage().contains("getChecked(int)"));
                    }
                }
            });
        } finally { g.close(); }
    }
}
