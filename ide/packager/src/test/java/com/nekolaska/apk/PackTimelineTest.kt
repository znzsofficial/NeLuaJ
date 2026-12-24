package com.nekolaska.apk

import com.nekolaska.apk.PackTimeline.Group
import org.junit.Assert.*
import org.junit.Test

class PackTimelineTest {
    @Test fun userConfirmationDoesNotCountAsCompilationTime() {
        var now = 30L
        val timeline = PackTimeline { now }
        timeline.change(PackStep.SNAPSHOT)
        now += 14
        timeline.change(PackStep.CONFIG)
        now += 6
        timeline.change(null)
        now += 90_000
        assertNull(timeline.current)
        assertEquals(20L, timeline.elapsed(Group.CHECK))
        timeline.change(PackStep.TEMPLATE)
        now += 40
        timeline.change(PackStep.COMPILE)
        assertEquals(60L, timeline.elapsed(Group.CHECK))
        assertEquals(Group.CODE, timeline.current)
        now += 21
        assertEquals(21L, timeline.elapsed(Group.CODE))
        timeline.change(null)
        now += 1000
        timeline.change(null)
        assertEquals(Group.CODE, timeline.last)
        assertEquals(21L, timeline.elapsed(Group.CODE))
        assertFalse(timeline.log().contains(PackStep.MERGE.title))
        assertNull(timeline.completedTimes())
    }

    @Test fun completedTimelineIncludesEveryRealStageInOrder() {
        var now = 0L
        val timeline = PackTimeline { now }
        for (step in PackStep.entries) {
            timeline.change(step)
            now += 10
        }
        timeline.change(null)
        assertEquals(Group.SIGN, timeline.last)
        assertEquals(30L, timeline.elapsed(Group.SIGN))
        assertEquals(PackStep.entries.map { "${it.title}  10 ms" }, timeline.log().lines())
        assertFalse(timeline.log().contains('%'))
        val restored = PackTimeline { now }
        restored.restore(longArrayOf(1))
        restored.restore(LongArray(PackStep.entries.size) { -1L })
        assertNull(restored.last)
        restored.restore(timeline.completedTimes())
        assertEquals(timeline.log(), restored.log())
        assertNull(restored.current)
    }
}
