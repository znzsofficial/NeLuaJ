package com.nekolaska.editor

import android.util.Log
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.nekolaska.language.NeLuaSource
import java.util.function.Consumer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One per editor window. Only immutable input crosses into the compiler thread. */
class NeLuaEditorTasks(activity: ComponentActivity) {
    private val resources = activity.resources
    private val cache = activity.cacheDir.absolutePath
    private val queue = EditorWorkQueue(activity.lifecycleScope, Dispatchers.IO.limitedParallelism(1)) {
        !activity.isFinishing && !activity.isDestroyed
    }

    fun preview(source: String, done: Consumer<NeLuaSource.Preview>) =
        queue.submit({
            try {
                NeLuaSource.preview(source)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                NeLuaSource.Preview(null, error.message?.take(300) ?: "NeLua preview unavailable")
            } catch (_: StackOverflowError) {
                NeLuaSource.Preview(null, "NeLua nesting limit")
            }
        }, done)

    fun layout(root: String?, source: String, done: Consumer<NeLuaLayoutPreview.Plan>) {
        val config = android.content.res.Configuration(resources.configuration)
        queue.submit({ NeLuaLayoutPreview.prepare(source, root, config) }, done)
    }

    fun checkConfig(source: String, done: Consumer<NeLuaConfig.Info>) =
        queue.submit({ NeLuaConfig.checkBuffer(source) }, done)

    fun settings(source: String, done: Consumer<NeLuaSettings>) =
        queue.submit({ NeLuaSettings.prepare(source) }, done)

    fun check(root: String, path: String, source: String, done: Consumer<String>) =
        queue.submit({ NeLuaProject.check(root, path, source) }, done)

    fun prepare(root: String, path: String, source: String, done: Consumer<NeLuaRun.Plan>) =
        queue.submit({ NeLuaRun.prepare(cache, root, path, source) }, done, NeLuaRun.Plan::discard)
}

/** Submit on the UI thread. A newer action supersedes any unclaimed result. */
internal class EditorWorkQueue(
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val alive: () -> Boolean
) {
    private var active: Job? = null

    fun <T : Any> submit(work: () -> T, done: Consumer<T>, discard: (T) -> Unit = {}) {
        active?.cancel()
        active = scope.launch {
            var pending: T? = null
            try {
                // Cancellation can win after the file is written but before main resumes.
                val result = withContext(io) { work().also { pending = it } }
                if (alive()) {
                    done.accept(result)
                    pending = null
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (failure: Exception) {
                Log.e("NeLuaEditor", "Editor action failed", failure)
            } finally {
                pending?.let(discard)
            }
        }
    }
}
