package com.nekolaska.editor

/** The native workbench only opens NeLua application sources. */
object EditorDialect {
    @JvmStatic fun usesNeLua(@Suppress("UNUSED_PARAMETER") source: String) = true
}
