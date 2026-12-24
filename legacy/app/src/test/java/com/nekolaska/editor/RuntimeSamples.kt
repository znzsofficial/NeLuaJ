package com.nekolaska.editor

/** Shared text only. The dialect suites never invoke compiled chunks. */
internal object RuntimeSamples {
    const val ADD = "seed+=2"
    const val INCOMPLETE = "local x = 1 x += (2"
}
