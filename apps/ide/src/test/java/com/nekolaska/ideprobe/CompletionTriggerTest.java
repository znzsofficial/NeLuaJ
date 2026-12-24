package com.nekolaska.ideprobe;

import org.junit.Test;

import static org.junit.Assert.*;

public class CompletionTriggerTest {
    @Test public void manualBlankLineRequestCannotLeakIntoTypingOrTaps() {
        var trigger = new CompletionTrigger();
        trigger.manual(15);
        trigger.dispatched();
        assertTrue(trigger.explicit(15));
        trigger.inserted(16, " ");
        assertFalse(trigger.explicit(16));
        trigger.manual(16);
        trigger.selection(16, false, true);
        assertFalse(trigger.explicit(16));
    }
    @Test public void firstConfigFieldCanBeRequestedBeforeSecondCharacter() {
        var trigger = new CompletionTrigger();
        trigger.configuration(true);
        trigger.inserted(1, "{");
        assertTrue(trigger.pending(1));
        trigger.inserted(2, "{}");
        trigger.selection(1, false, false);
        assertTrue(trigger.pending(1));
        trigger.configuration(false);
        trigger.manual(1);
        assertFalse(trigger.pending(1));
    }

    @Test public void duplicateSelectionKeepsTheAcceptedGestureWhileLateCompositionRearmsOnce() {
        var trigger = new CompletionTrigger();
        trigger.inserted(6, "ti");
        trigger.dispatched();
        trigger.selection(6, false, false);
        assertTrue(trigger.requested(6));
        assertTrue(trigger.pending(6));
        assertTrue(trigger.deferWhileComposing(6));
        assertFalse(trigger.deferWhileComposing(6));
        assertFalse(trigger.requested(6));
        assertTrue(trigger.pending(6));
        trigger.dispatched();
        trigger.selection(5, false, false);
        assertFalse(trigger.deferWhileComposing(6));
        assertFalse(trigger.pending(6));
        trigger.manual(6);
        assertFalse(trigger.requested(6));
        trigger.dispatched();
        trigger.inserted(6, "题");
        assertFalse(trigger.requested(6));
        assertTrue(trigger.pending(6));
    }

    @Test public void automaticSwitchKeepsManualChoicesAndPairedArgumentsIndependent() {
        var trigger = new CompletionTrigger();
        trigger.inserted(8, "()");
        trigger.selection(8, false, false);
        trigger.selection(7, false, false);
        assertTrue(trigger.pending(7));
        trigger.selection(8, false, false);
        assertFalse(trigger.pending(8));
        trigger.inserted(9, "x\ny");
        assertFalse(trigger.pending(9));
        trigger.automatic(false);
        trigger.inserted(9, "()");
        trigger.selection(8, false, false);
        assertFalse(trigger.pending(8));
        trigger.deleted("ui.", 3, "x");
        assertFalse(trigger.pending(3));
        trigger.manual(3);
        assertTrue(trigger.pending(3));
        trigger.automatic(true);
        assertFalse(trigger.pending(3));
        trigger.inserted(5, "中文");
        while (trigger.nextCommitDelay() > 0) { }
        assertTrue(trigger.pending(5));
        trigger.selection(5, false, true);
        assertFalse(trigger.pending(5));
    }

    @Test public void pageKeysCheckOnlyOneViewportOfLazyCandidates() {
        assertEquals(17, CompletionLayout.pageChoice(10, 8, 4096, true, i -> true));
        assertEquals(4, CompletionLayout.pageChoice(10, 8, 4096, false, i -> i != 3));
        assertEquals(4095, CompletionLayout.pageChoice(4093, 8, 4096, true, i -> true));
        assertEquals(0, CompletionLayout.pageChoice(0, 8, 4096, false, i -> true));
        var probes = new int[1];
        assertEquals(10, CompletionLayout.pageChoice(10, 8, 4096, true, i -> {
            probes[0]++;
            return false;
        }));
        assertEquals(7, probes[0]);
    }

    @Test public void backspaceRestoresPrefixesAndArgumentHintsButIgnoresBlockEdits() {
        var trigger = new CompletionTrigger();
        for (String text : new String[]{"obj.", "obj:me", "load(", "load(a,", "name"}) {
            trigger.deleted(text, text.length(), "x");
            assertTrue(trigger.pending(text.length()));
        }
        trigger.deleted("obj.", 4, "😀");
        assertTrue(trigger.pending(4));
        for (String removed : new String[]{"", "xy", "xxa", "\r", "\n", "\r\n"}) {
            trigger.deleted("obj.", 4, removed);
            assertFalse(trigger.pending(4));
        }
        trigger.deleted("obj ", 4, "x");
        assertFalse(trigger.pending(4));
        trigger.deleted("obj", 4, "x");
        assertFalse(trigger.pending(4));
    }

    @Test public void selectionTapAndRebindCannotRearmAnOldInputAtTheSameOffset() {
        var trigger = new CompletionTrigger();
        trigger.inserted(8, 1);
        trigger.selection(8, false, false);
        assertTrue(trigger.pending(8));
        trigger.selection(9, false, false);
        trigger.selection(8, false, false);
        assertFalse(trigger.pending(8));
        trigger.inserted(8, 1);
        trigger.selection(8, false, true);
        assertFalse(trigger.pending(8));
        trigger.inserted(8, 1);
        trigger.selection(8, true, false);
        assertFalse(trigger.pending(8));
        trigger.inserted(8, 1);
        trigger.reset();
        assertFalse(trigger.pending(8));
        assertEquals(0, trigger.nextCommitDelay());
    }

    @Test public void commitPollingIsBoundedAndRestartsForNewInput() {
        var trigger = new CompletionTrigger();
        trigger.inserted(2, 1);
        int elapsed = 0;
        for (int i = 0; i < 10; i++) elapsed += trigger.nextCommitDelay();
        assertTrue(elapsed > 500 && elapsed < 2000);
        assertEquals(0, trigger.nextCommitDelay());
        trigger.inserted(3, 1);
        assertTrue(trigger.nextCommitDelay() > 0);
        trigger.inserted(90, 81);
        assertFalse(trigger.pending(90));
    }
}
