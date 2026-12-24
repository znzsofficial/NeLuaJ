package com.nekolaska.rules;

import org.junit.Test;
import static org.junit.Assert.*;

public class JavaSetterRulesTest {
    @Test public void getterKeysMustResolveBackToTheOriginalMethod() {
        for (boolean predicate : new boolean[]{false, true}) {
            String prefix = predicate ? "is" : "get";
            assertNull(JavaSetterRules.getterName("", predicate));
            assertNull(JavaSetterRules.getterName("class", predicate));
            assertEquals(prefix + "URL", JavaSetterRules.getterName("URL", predicate));
            assertEquals(prefix + "URL", JavaSetterRules.getterName("uRL", predicate));
            assertEquals("uRL", JavaSetterRules.getterKey(prefix + "URL"));
            assertEquals("enabled", JavaSetterRules.getterKey(prefix + "Enabled"));
            assertNull(JavaSetterRules.getterKey(prefix));
            assertNull(JavaSetterRules.getterKey(prefix + "Class"));
            assertNull(JavaSetterRules.getterKey(prefix + "value"));
            assertNull(JavaSetterRules.getterKey(prefix + "\u212Aey")); // Kelvin sign lowercases to k, which maps back to K.
        }
        assertNull(JavaSetterRules.getterKey("setEnabled"));
    }

    @Test public void keysRoundTripWithoutAcronymOrEmptyKeyGuesses() {
        assertNull(JavaSetterRules.setterName(""));
        assertEquals("setURL", JavaSetterRules.setterName("URL"));
        assertEquals("uRL", JavaSetterRules.propertyKey("setURL", false));
        assertNull(JavaSetterRules.propertyKey("setvalue", false));
        assertEquals("onClickListener", JavaSetterRules.propertyKey("setOnClickListener", false));
        assertEquals("onClick", JavaSetterRules.propertyKey("setOnClickListener", true));
        assertNull(JavaSetterRules.propertyKey("setOnListener", true));
        assertNull(JavaSetterRules.listenerName("on"));
        assertNull(JavaSetterRules.listenerName("click"));
    }

    @Test public void requireFixedUnaryVoidInstanceBeforeInspectingTheInterface() {
        String name = "setOnClickListener";
        assertTrue(JavaSetterRules.listenerCandidate(name, 1, false, false, true));
        assertTrue(JavaSetterRules.listenerCandidate("setOnListener", 1, false, false, true));
        assertFalse(JavaSetterRules.listenerCandidate(name, 2, false, false, true));
        assertFalse(JavaSetterRules.listenerCandidate(name, 1, true, false, true));
        assertFalse(JavaSetterRules.listenerCandidate(name, 1, false, true, true));
        assertFalse(JavaSetterRules.listenerCandidate(name, 1, false, false, false));
        assertFalse(JavaSetterRules.listenerCandidate("setOnClick", 1, false, false, true));
    }
}
