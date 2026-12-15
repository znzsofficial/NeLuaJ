package com.nekolaska.editor

import java.io.File
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Test

class NeLuaEditorTasksTest {
    private class Manual : CoroutineDispatcher() {
        private val tasks = ArrayDeque<Runnable>()
        override fun dispatch(context: CoroutineContext, block: Runnable) { tasks.addLast(block) }
        fun drain() { while (tasks.isNotEmpty()) tasks.removeFirst().run() }
    }

    private val main = Manual()
    private val io = Manual()
    private val scope = CoroutineScope(SupervisorJob() + main)
    private var open = true
    private val queue = EditorWorkQueue(scope, io) { open }
    private val events = mutableListOf<String>()
    private fun submit(name: String) = queue.submit(
        { events.add("work $name"); name }, { events.add("show $it") }, { events.add("drop $it") }
    )

    @Test fun replaceBetweenWriteAndDelivery() {
        submit("a")
        main.drain()
        io.drain()
        submit("b")
        main.drain()
        io.drain()
        main.drain()
        scope.cancel()
        assertEquals(listOf("work a", "drop a", "work b", "show b"), events)
    }

    @Test fun destructionDiscardsPendingFile() {
        submit("a")
        main.drain()
        io.drain()
        scope.cancel()
        main.drain()
        assertEquals(listOf("work a", "drop a"), events)
    }

    @Test fun queuedWorkIsSkippedAndFinishingScreenGetsNoCallback() {
        submit("a")
        main.drain()
        submit("b")
        main.drain()
        io.drain()
        open = false
        main.drain()
        assertEquals(listOf("work b", "drop b"), events)
    }

    @Test fun editorActionsStillParseWithLegacyEngine() {
        val result = LuaSyntax.check(File("src/main/assets/activities/main/Actions.lua").readText())
        assertEquals(result.message, LuaSyntax.Status.OK, result.status)
    }
}
