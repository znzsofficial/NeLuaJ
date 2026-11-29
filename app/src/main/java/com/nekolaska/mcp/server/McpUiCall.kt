package com.nekolaska.mcp.server

import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** A bounded wait, with separate ownership for queued and already-running UI work.
 * Abandoning a running callback does not interrupt it or release its file-token pin.
 * The callback uses only its captured payload, never the worker's Lua interpreter.
 */
internal class McpUiCall<T>(
    private val release: () -> Unit,
    private val nanoTime: () -> Long = System::nanoTime,
    private val action: () -> T,
) : Runnable {
    private val state = Any()
    private var started = false
    private var abandoned = false
    private var window: WaitWindow? = null
    private val result = CompletableFuture<T>()

    private inner class WaitWindow(private val timeoutMillis: Long, private val cancelled: () -> Boolean) {
        private val deadline = nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
        private val waiter = Thread.currentThread()

        fun remaining(): Long {
            if (waiter.isInterrupted) throw InterruptedException("MCP editor wait interrupted")
            if (cancelled()) throw CancellationException("MCP editor wait cancelled")
            val remaining = deadline - nanoTime()
            if (remaining <= 0) throw TimeoutException("MCP editor did not respond within ${timeoutMillis}ms")
            return remaining
        }
    }

    override fun run() {
        val rejected = synchronized(state) {
            if (started || abandoned) return
            val wait = window ?: return
            // The waiter may not have observed cancellation or the deadline yet.
            val failure = runCatching { wait.remaining() }.exceptionOrNull()
            if (failure == null) started = true else abandoned = true
            failure
        }
        try {
            if (rejected != null) result.completeExceptionally(rejected)
            else result.complete(action())
        } catch (error: Throwable) {
            result.completeExceptionally(error)
        } finally {
            release()
        }
    }

    fun abandon() {
        val releaseQueued = synchronized(state) {
            if (abandoned) return
            abandoned = true
            !started
        }
        if (releaseQueued) release()
    }

    /** [cancelled] is also checked while claiming queued work and must not block. */
    fun await(timeoutMillis: Long, post: (Runnable) -> Unit = {}, cancelled: () -> Boolean): T {
        val wait = WaitWindow(timeoutMillis, cancelled)
        synchronized(state) {
            check(window == null) { "MCP editor call already submitted" }
            window = wait
        }
        try {
            wait.remaining()
            post(this)
            while (true) {
                val remaining = wait.remaining()
                try { return result.get(minOf(remaining, TimeUnit.MILLISECONDS.toNanos(50)), TimeUnit.NANOSECONDS) }
                catch (_: TimeoutException) { /* Check the overall deadline and cancellation. */ }
                catch (error: ExecutionException) {
                    if (synchronized(state) { !started }) throw error.cause ?: error
                    throw error
                }
            }
        } finally {
            abandon()
        }
    }
}
