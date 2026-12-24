package com.nekolaska.agent

import java.util.concurrent.locks.ReentrantLock

/** Serializes conversation record publication across Activity Lua runtimes. */
object ConversationStoreLock {
    @JvmField val LOCK = ReentrantLock()
}
