package com.nekolaska.io

/** Host integration tests use the same fault injection points as the local journal tests. */
object MutationTestHook {
    var checkpoint: ((String) -> Unit)?
        get() = FileMutationEngine.checkpoint
        set(value) { FileMutationEngine.checkpoint = value }
}
