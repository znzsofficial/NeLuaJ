package com.nekolaska.ui;

import org.junit.Test;
import java.util.ArrayDeque;
import com.nekolaska.ui.PageRequests.ChildResult;
import static org.junit.Assert.*;
import static com.nekolaska.ui.PageRequests.Kind.*;
import static com.nekolaska.ui.PageRequests.Decision.*;

public class PageRequestsTest {
    @Test public void externalAndExistingRequestsBlockEachOtherWithoutStealingResults() {
        for (var kind : new PageRequests.Kind[]{CHILD, DOCUMENT, PERMISSION, EXPORT}) {
            var page = new PageRequests<Object>();
            Object first = new Object(), second = new Object();
            String permission = kind == PERMISSION ? "camera" : null;
            int code = page.begin(kind, first, permission);
            assertEquals(-1, page.begin(EXTERNAL, second, null));
            page.arrive(EXTERNAL, code, null, ignored -> fail("wrong channel"));
            page.resumed();
            assertSame(first, page.take(kind, code));

            int external = page.begin(EXTERNAL, second, null);
            assertEquals(code + 1, external);
            assertEquals(-1, page.begin(kind, first, permission));
            page.arrive(kind, external, kind == CHILD ? ChildResult.failed() : null,
                    ignored -> fail("wrong channel"));
            assertSame(second, page.take(EXTERNAL, external));
        }
    }

    @Test public void cancelledExternalAndDuplicatesCannotCompleteTheNextExternal() {
        var page = new PageRequests<Object>();
        var owner = new Object();
        int old = page.begin(EXTERNAL, owner, null);
        page.arrive(EXTERNAL, old, null, ignored -> fail("cancelled"));
        page.cancel(owner);
        int code = page.begin(EXTERNAL, owner, null);
        assertTrue(code > old);
        page.arrive(EXTERNAL, old, null, ignored -> fail("late"));
        page.arrive(EXTERNAL, code + 1, null, ignored -> fail("wrong code"));
        var replies = new ArrayDeque<Object>();
        page.arrive(EXTERNAL, code, null, replies::add);
        page.arrive(EXTERNAL, code, null, ignored -> fail("duplicate"));
        assertTrue(replies.isEmpty());
        assertEquals(-1, page.begin(EXTERNAL, owner, null));
        page.resumed();
        page.arrive(EXTERNAL, code, null, ignored -> fail("replay"));
        assertSame(owner, replies.remove());
        assertTrue(replies.isEmpty());
    }

    @Test public void externalAcrossRecreationKeepsOnlyCursorAndUnclaimedChildScalar() {
        var old = new PageRequests<Object>();
        var scalar = ChildResult.success(false);
        old.restore(old.next(), -1, scalar);
        int code = old.begin(EXTERNAL, new Object(), null);
        var retained = old.retain();
        old.arrive(EXTERNAL, code, null, ignored -> fail("old continuation"));
        assertEquals(new PageRequests.Snapshot(code + 1, -1, scalar), old.snapshot());
        old.clear();
        old.resumed();

        var page = new PageRequests<Object>();
        page.restore(retained);
        var owner = new Object();
        int current = page.begin(EXTERNAL, owner, null);
        assertEquals(code + 1, current);
        page.arrive(EXTERNAL, code, null, ignored -> fail("previous page"));
        page.resumed();
        assertSame(owner, page.take(EXTERNAL, current));
        assertEquals(scalar, page.consumeRestored());
        assertNull(page.consumeRestored());
    }

    @Test public void lateChildAfterStateSaveSurvivesConfigurationChangeOnce() {
        for (var child : new ChildResult[]{ChildResult.success(false), ChildResult.success(null),
                ChildResult.failed(), ChildResult.cancelled()}) {
            var old = new PageRequests<Object>();
            int code = old.begin(CHILD, new Object(), null);
            var bundle = old.snapshot();
            var retained = old.retain();
            old.arrive(CHILD, code, child, ignored -> fail("old callback"));
            old.arrive(CHILD, code, ChildResult.success("duplicate"), ignored -> fail("duplicate"));
            old.clear();
            old.clear();
            old.arrive(CHILD, code, ChildResult.success("late"), ignored -> fail("closed"));
            var next = new PageRequests<Object>();
            next.restore(retained);
            next.restore(bundle.next(), bundle.child(), bundle.outcome());
            next.resumed();
            assertEquals(child, next.consumeRestored());
            next.arrive(CHILD, code, child, ignored -> fail("replayed result"));
            next.restore(retained);
            assertNull(next.consumeRestored());
            assertTrue(next.begin(CHILD, new Object(), null) > code);
        }
    }

    @Test public void retentionNeverRevivesCancelledChildOrSystemGrant() {
        for (var kind : PageRequests.Kind.values()) {
            var old = new PageRequests<Object>();
            var owner = new Object();
            var queue = new ArrayDeque<Runnable>();
            int code = old.next();
            Runnable release = old.post(owner, queue::add, () -> old.begin(kind, owner, "camera"));
            queue.remove().run();
            old.arrive(kind, code, kind == CHILD ? ChildResult.success(1L) : null,
                    ignored -> fail("old continuation"));
            var retained = old.retain();
            if (kind == CHILD) release.run();
            old.clear();
            queue.forEach(Runnable::run);
            var next = new PageRequests<Object>();
            next.restore(retained);
            next.resumed();
            assertNull(next.consumeRestored());
            assertTrue(next.begin(CHILD, new Object(), null) > code);
        }
    }

    @Test public void settledTicketBlocksUiEffectsBeforeProviderCleanup() {
        var queue = new ArrayDeque<Runnable>();
        var active = new java.util.concurrent.atomic.AtomicBoolean(true);
        var page = new PageRequests<Object>(ignored -> active.get());
        var saved = ChildResult.success(42L);
        page.restore(page.next(), -1, saved);
        page.resumed();
        page.post(new Object(), queue::add, page::consumeRestored);
        page.post(new Object(), queue::add, () -> fail("finish after cancellation"));
        active.set(false);
        while (!queue.isEmpty()) queue.remove().run();
        assertEquals(saved, page.consumeRestored());
    }

    @Test public void cancellationWhilePausedDropsGrantAndCannotCancelReusedReceiver() {
        for (var kind : PageRequests.Kind.values()) {
            var queue = new ArrayDeque<Runnable>();
            var active = new java.util.concurrent.atomic.AtomicBoolean(true);
            var page = new PageRequests<Object>(ignored -> active.get());
            var receiver = new Object();
            int code = page.next();
            Runnable release = page.post(receiver, queue::add, () -> page.begin(kind, receiver, "camera"));
            queue.remove().run();
            page.arrive(kind, code, kind == CHILD ? ChildResult.failed() : null, ignored -> fail("late grant"));
            active.set(false);
            assertEquals(-1, page.snapshot().child());
            assertNull(page.snapshot().outcome());
            page.resumed();
            active.set(true);
            page.post(receiver, queue::add, () -> page.begin(CHILD, receiver, null));
            queue.remove().run();
            release.run();
            queue.remove().run();
            assertSame(receiver, page.take(CHILD, code + 1));
        }
    }

    @Test public void destroyInvalidatesAlreadyPostedLaunchAndResumeMessages() {
        var page = new PageRequests<Object>();
        var queue = new ArrayDeque<Runnable>();
        page.whenResumed(() -> fail("stale callback"));
        page.resumed();
        page.drain(queue::add);
        page.post(new Object(), queue::add, () -> fail("stale navigation"));
        page.clear();
        page.resumed();
        while (!queue.isEmpty()) queue.remove().run();
        assertFalse(page.interactive());
    }

    @Test public void deferredCompletionsRecheckResumeAndNeverSurviveClear() {
        var page = new PageRequests<Object>();
        var queue = new ArrayDeque<Runnable>();
        var events = new StringBuilder();
        page.whenResumed(() -> events.append("a"));
        page.resumed();
        page.drain(queue::add);
        page.paused();
        queue.remove().run();
        assertEquals("", events.toString());
        page.whenResumed(() -> events.append("b"));
        page.resumed();
        page.drain(queue::add);
        while (!queue.isEmpty()) queue.remove().run();
        assertEquals("ab", events.toString());
        page.paused();
        page.whenResumed(() -> events.append("old"));
        page.clear();
        page.resumed();
        page.drain(queue::add);
        assertTrue(queue.isEmpty());
    }
    @Test public void pausedResultsResumeOnceWithSlotFreeForChainedRequests() {
        for (var kind : PageRequests.Kind.values()) {
            var requests = new PageRequests<Object>();
            requests.resumed();
            var owner = new Object();
            int code = requests.begin(kind, owner, "camera");
            requests.paused();
            var result = kind == CHILD ? ChildResult.success(false) : null;
            requests.arrive(kind, code, result, reply -> {
                assertSame(owner, reply);
                assertTrue(requests.interactive());
                assertEquals(code + 1, requests.begin(CHILD, owner, null));
            });
            requests.arrive(kind, code, result, reply -> fail("duplicate"));
            assertTrue(requests.matches(kind, code));
            requests.resumed();
            requests.resumed();
            assertEquals(code + 1, requests.childCode());
            assertNull(requests.consumeRestored());
        }
    }

    @Test public void recreationBetweenArrivalAndResumeRetainsOnlyChildOutcome() {
        for (var kind : PageRequests.Kind.values()) {
            var requests = new PageRequests<Object>();
            int code = requests.begin(kind, new Object(), "camera");
            var outcome = kind == CHILD ? ChildResult.success(false) : null;
            requests.arrive(kind, code, outcome, reply -> fail("destroyed owner"));
            var saved = requests.snapshot();
            requests.clear();
            requests.resumed();
            var replacement = new PageRequests<Object>();
            replacement.restore(saved.next(), saved.child(), saved.outcome());
            replacement.arrive(kind, code, outcome, reply -> fail("late result"));
            replacement.resumed();
            assertEquals(outcome, replacement.consumeRestored());
            assertNull(replacement.consumeRestored());
            assertTrue(replacement.begin(DOCUMENT, new Object(), null) > code);
        }
    }

    @Test public void orphanArrivingBeforeResumeBeatsCancellationEvenAcrossAnotherSave() {
        var old = new PageRequests<Object>();
        int code = old.begin(CHILD, new Object(), null);
        var parent = new PageRequests<Object>();
        parent.restore(old.next(), code);
        parent.arrive(CHILD, code, ChildResult.failed(), reply -> assertNull(reply));
        assertEquals(-1, parent.snapshot().child());
        assertEquals(ChildResult.failed(), parent.snapshot().outcome());
        parent.resumed();
        assertEquals(ChildResult.failed(), parent.consumeRestored());
        assertNull(parent.snapshot().outcome());
    }

    @Test public void releaseBetweenArrivalAndResumeSuppressesGrantAndSavedOutcome() {
        for (var kind : PageRequests.Kind.values()) {
            var queue = new ArrayDeque<Runnable>();
            var requests = new PageRequests<Object>();
            var owner = new Object();
            int code = requests.next();
            Runnable release = requests.post(owner, queue::add, () -> requests.begin(kind, owner, "camera"));
            queue.remove().run();
            requests.arrive(kind, code, kind == CHILD ? ChildResult.success(42L) : null,
                    reply -> fail("released owner"));
            release.run();
            assertEquals(-1, requests.snapshot().child());
            assertNull(requests.snapshot().outcome());
            requests.resumed();
            queue.remove().run();
            assertTrue(requests.begin(DOCUMENT, new Object(), null) > code);
        }
    }

    @Test public void detachedSystemCallbackCannotGrantAccessBeforeQueuedCleanup() {
        for (var kind : new PageRequests.Kind[]{DOCUMENT, PERMISSION}) {
            var queue = new ArrayDeque<Runnable>();
            var requests = new PageRequests<Object>();
            var owner = new Object();
            int code = requests.next();
            Runnable release = requests.post(owner, queue::add, () -> requests.begin(kind, owner, "camera"));
            queue.remove().run();
            release.run();
            // Platform callback runs ahead of the posted removal of the owner.
            assertNull(requests.take(kind, code));
            assertFalse(requests.matches(kind, code));
            var other = new Object();
            int next = requests.begin(kind, other, "camera");
            queue.remove().run();
            assertSame(other, requests.take(kind, next));
        }
    }

    @Test public void detachedChildCannotBecomeAnInheritedResult() {
        var queue = new ArrayDeque<Runnable>();
        var requests = new PageRequests<Object>();
        var owner = new Object();
        Runnable release = requests.post(owner, queue::add, () -> requests.begin(CHILD, owner, null));
        queue.remove().run();
        int code = requests.childCode();
        release.run();
        assertEquals(-1, requests.childCode());
        var recreated = new PageRequests<Object>();
        recreated.restore(requests.next(), requests.childCode());
        assertFalse(recreated.matches(CHILD, code));
        assertNull(requests.completeChild(code, ChildResult.failed()));
        assertNull(requests.consumeRestored());
        queue.remove().run();
    }

    @Test public void releasedPickerDoesNotBlockTheNextOwnerBeforeCleanup() {
        var queue = new ArrayDeque<Runnable>();
        var requests = new PageRequests<Object>();
        var old = new Object();
        int code = requests.next();
        Runnable release = requests.post(old, queue::add, () -> requests.begin(DOCUMENT, old, null));
        queue.remove().run();
        release.run();
        var current = new Object();
        int next = requests.begin(PERMISSION, current, "camera");
        assertTrue(next > code);
        assertFalse(requests.matches(DOCUMENT, code));
        queue.remove().run();
        assertSame(current, requests.take(PERMISSION, next));
    }

    @Test public void allDialogsShareOneSlotButLateResultsCannotCrossChannels() {
        var requests = new PageRequests<Object>();
        Object first = new Object(), second = new Object();
        int picker = requests.begin(DOCUMENT, first, null);
        assertEquals(-1, requests.begin(CHILD, second, null));
        assertFalse(requests.matches(CHILD, picker));
        assertTrue(requests.matches(DOCUMENT, picker));
        requests.cancel(first);
        int code = requests.begin(PERMISSION, second, "camera");
        requests.cancel(first);
        assertFalse(requests.matches(DOCUMENT, picker));
        assertFalse(requests.matches(PERMISSION, picker));
        assertThrows(IllegalStateException.class, () -> requests.take(CHILD, code));
        assertSame(second, requests.take(PERMISSION, code));
        assertFalse(requests.matches(PERMISSION, code));
    }

    @Test public void approximateGrantDoesNotImplyPreciseLocation() {
        var requests = new PageRequests<Object>();
        String fine = "android.permission.ACCESS_FINE_LOCATION";
        requests.begin(PERMISSION, new Object(), fine);
        var names = PageRequests.permissionGroup(fine);
        assertEquals("android.permission.ACCESS_COARSE_LOCATION", names[1]);
        assertEquals(DENIED, requests.decision(names, new int[]{-1,0}, 0));
        assertEquals(GRANTED, requests.decision(names, new int[]{0,0}, 0));
        assertEquals(CANCELLED, requests.decision(new String[]{fine}, new int[]{0}, 0));
    }

    @Test public void interruptedOrMismatchedPermissionCannotSucceed() {
        var requests = new PageRequests<Object>();
        requests.begin(PERMISSION, new Object(), "camera");
        String[] camera = {"camera"};
        assertEquals(CANCELLED, requests.decision(new String[0], new int[0], 0));
        assertEquals(CANCELLED, requests.decision(camera, new int[0], 0));
        assertEquals(CANCELLED, requests.decision(new String[]{"mic"}, new int[]{0}, 0));
        assertEquals(DENIED, requests.decision(camera, new int[]{-1}, 0));
        assertEquals(GRANTED, requests.decision(camera, new int[]{0}, 0));
        requests.clear();
        assertEquals(CANCELLED, requests.decision(camera, new int[]{0}, 0));
    }

    @Test public void onlyChildRequestsSurviveRecreation() {
        for (var kind : PageRequests.Kind.values()) {
            var old = new PageRequests<Object>();
            int code = old.begin(kind, new Object(), "camera");
            var restored = new PageRequests<Object>();
            restored.restore(old.next(), old.childCode());
            if (kind == CHILD) assertNull(restored.take(CHILD, code));
            else assertFalse(restored.matches(kind, code));
            int next = restored.begin(DOCUMENT, new Object(), null);
            assertTrue(next > code);
            assertFalse(restored.matches(DOCUMENT, code));
        }
    }

    @Test public void orphanedOutcomeSurvivesAnotherRecreationExactlyOnce() {
        for (ChildResult outcome : new ChildResult[]{ChildResult.success(false), ChildResult.success(null),
                ChildResult.cancelled(), ChildResult.failed()}) {
            var original = new PageRequests<Object>();
            int code = original.begin(CHILD, new Object(), null);
            var recreated = new PageRequests<Object>();
            recreated.restore(original.next(), original.childCode(), ChildResult.success("stale"));
            assertNull(recreated.completeChild(code, outcome));
            assertFalse(recreated.matches(CHILD, code));
            var saved = recreated.restored();
            var second = new PageRequests<Object>();
            second.restore(recreated.next(), recreated.childCode(), ChildResult.saved(saved.value(), saved.reason()));
            assertEquals(outcome, second.consumeRestored());
            assertNull(second.consumeRestored());
        }
        assertNull(ChildResult.saved("stale", "unknown"));
        assertNull(ChildResult.saved("stale", "failed").value());
    }

    @Test public void cancelledUiActionsCannotConsumeRestoredDataOrDismissThePage() {
        var queue = new ArrayDeque<Runnable>();
        var requests = new PageRequests<Object>();
        var saved = ChildResult.success(42L);
        requests.restore(requests.next(), -1, saved);
        Runnable read = requests.post(new Object(), queue::add, requests::consumeRestored);
        Runnable finish = requests.post(new Object(), queue::add, () -> fail("cancelled finish"));
        read.run();
        finish.run();
        while (!queue.isEmpty()) queue.remove().run();
        assertEquals(saved, requests.consumeRestored());
    }

    @Test public void liveReplyIsNotReplayedAndItsDelayedCleanupCannotCancelTheNextChild() {
        var queue = new ArrayDeque<Runnable>();
        var requests = new PageRequests<Object>();
        Object first = new Object(), second = new Object();
        Runnable release = requests.post(first, queue::add, () -> requests.begin(CHILD, first, null));
        queue.remove().run();
        assertSame(first, requests.completeChild(requests.childCode(), ChildResult.failed()));
        assertNull(requests.restored());
        int next = requests.begin(CHILD, second, null);
        release.run();
        release.run();
        queue.remove().run();
        assertTrue(queue.isEmpty());
        assertSame(second, requests.completeChild(next, ChildResult.success(false)));
        assertNull(requests.restored());
    }

    @Test public void pickerAcceptsOneMimeFilterOnly() {
        for (String input : new String[]{"image/*", "*/*", "application/ld+json", "text/plain"})
            assertTrue(input, PageRequests.validMime(input));
        for (String input : new String[]{"*/plain", "file:///tmp", "text/html; charset=utf-8",
                "image/png,image/jpeg", "text/plain\n", "image/" + "x".repeat(128)})
            assertFalse(input, PageRequests.validMime(input));
    }

    @Test public void orphanWithoutResultReleasesSlotExactlyOnceWhenParentResumes() {
        var old = new PageRequests<Object>();
        int child = old.begin(CHILD, new Object(), null);
        var recreated = new PageRequests<Object>();
        recreated.restore(old.next(), child, ChildResult.success("obsolete"));
        assertNull(recreated.restored());
        recreated.resumed();
        recreated.resumed();
        assertEquals(ChildResult.cancelled(), recreated.consumeRestored());
        assertNull(recreated.consumeRestored());
        Object owner = new Object();
        int next = recreated.begin(CHILD, owner, null);
        assertTrue(next > child);
        recreated.resumed();
        assertNull(recreated.completeChild(child, ChildResult.success(42L)));
        assertSame(owner, recreated.completeChild(next, ChildResult.success(7L)));
        assertNull(recreated.consumeRestored());
    }

    @Test public void realOutcomeBeatsFallbackAndCannotReplayAcrossRestoreOrDuplicateDelivery() {
        var old = new PageRequests<Object>();
        int child = old.begin(CHILD, new Object(), null);
        var parent = new PageRequests<Object>();
        parent.restore(old.next(), child);
        assertNull(parent.completeChild(child, ChildResult.success(false)));
        assertNull(parent.completeChild(child, ChildResult.failed()));
        parent.resumed();
        assertEquals(ChildResult.success(false), parent.consumeRestored());
        parent.restore(old.next(), child);
        parent.resumed();
        assertNull(parent.consumeRestored());
        assertFalse(parent.matches(CHILD, child));
    }

    @Test public void busyNavigationCannotReplaceUnclaimedResultOrRewindLiveRequest() {
        var parent = new PageRequests<Object>();
        var saved = ChildResult.failed();
        parent.restore(parent.next(), -1, saved);
        Object owner = new Object();
        int document = parent.begin(DOCUMENT, owner, null);
        parent.restore(document, -1, ChildResult.cancelled());
        assertEquals(-1, parent.begin(CHILD, new Object(), null));
        assertEquals(saved, parent.restored());
        assertSame(owner, parent.take(DOCUMENT, document));
        assertTrue(parent.begin(CHILD, owner, null) > document);
        assertNull(parent.consumeRestored());
    }
}
