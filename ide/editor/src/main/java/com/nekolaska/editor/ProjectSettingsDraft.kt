package com.nekolaska.editor

import com.nekolaska.config.ModuleSelection
import com.nekolaska.config.ProjectConfig
import com.nekolaska.layout.RuntimeProfile
import org.json.JSONObject

/** Immutable editor input. No file access, module loading or JSON object reserialization. */
internal class ProjectSettingsDraft(private val source: String) {
    data class Fields(val name: String, val packageName: String, val version: String, val code: String,
                      val permissions: Set<String> = emptySet(), val icon: String = "",
                      val runtime: RuntimeProfile = RuntimeProfile.LITE, val trustedJava: Boolean = false,
                      val experimentalSyncUi: Boolean = false,
                      val minSdk: Int = ProjectConfig.MIN_SDK, val targetSdk: Int = ProjectConfig.DEFAULT_TARGET_SDK,
                      val edgeToEdge: Boolean = false, val orientation: String = "system",
                      // null means automatic selection, [] means VM only.
                      val jvmModules: List<String>? = null,
                      val pages: Map<String, String> = emptyMap(), val endpoints: Map<String, String> = emptyMap())

    enum class Modules { AUTOMATIC, VM_ONLY, EXPLICIT }
    val modules: Modules

    private val ranges = linkedMapOf<String, IntRange>()
    val initial: Fields

    init {
        val config = ProjectConfig.parse(source) { key, start, end -> ranges[key] = start until end }
        initial = Fields(config.appName, config.packageName, config.versionName, config.versionCode.toString(),
            config.permissions, config.icon.orEmpty(), config.runtime, config.trustedJava, config.experimentalSyncUi,
            config.minSdk, config.targetSdk, config.edgeToEdge, config.orientation,
            config.jvmModules.takeUnless { config.automaticJvm }, config.pages, config.endpoints)
        modules = when (config.selection.mode) {
            ModuleSelection.Mode.AUTO, ModuleSelection.Mode.OWNER_AUTO -> Modules.AUTOMATIC
            ModuleSelection.Mode.VM -> Modules.VM_ONLY
            ModuleSelection.Mode.EXPLICIT -> Modules.EXPLICIT
        }
    }

    private fun entries(map: Map<String, String>) = map.entries.joinToString(", ", "{", "}") { (key, value) ->
        JSONObject.quote(key) + ": " + JSONObject.quote(value)
    }

    /** One contiguous editor operation, with original spelling and whitespace between changes. */
    fun edit(fields: Fields): SettingsEdit? {
        val values = linkedMapOf<String, String>()
        // ProjectConfig trims ASCII padding after rejecting controls. Mirror
        // the effective label without hiding invalid newlines or tabs.
        val name = fields.name.trim(' ')
        if (name != initial.name) values["appName"] = JSONObject.quote(name)
        if (fields.packageName != initial.packageName) values["packageName"] = JSONObject.quote(fields.packageName)
        if (fields.version != initial.version) values["versionName"] = JSONObject.quote(fields.version)
        if (fields.code != initial.code) {
            // Never splice an arbitrary form string as a JSON token.
            values["versionCode"] = if (fields.code.matches(Regex("[1-9][0-9]{0,9}"))) fields.code else "null"
        }
        if (fields.permissions != initial.permissions)
            values["permissions"] = fields.permissions.joinToString(", ", "[", "]") { JSONObject.quote(it) }
        if (fields.runtime != initial.runtime) values["runtime"] = JSONObject.quote(fields.runtime.id)
        if (fields.trustedJava != initial.trustedJava) values["trustedJava"] = fields.trustedJava.toString()
        if (fields.experimentalSyncUi != initial.experimentalSyncUi)
            values["experimentalSyncUi"] = fields.experimentalSyncUi.toString()
        if (fields.minSdk != initial.minSdk) values["minSdk"] = fields.minSdk.toString()
        if (fields.targetSdk != initial.targetSdk) values["targetSdk"] = fields.targetSdk.toString()
        if (fields.edgeToEdge != initial.edgeToEdge) values["edgeToEdge"] = fields.edgeToEdge.toString()
        if (fields.orientation != initial.orientation) values["orientation"] = JSONObject.quote(fields.orientation)
        val remove = mutableSetOf<String>()
        if (fields.icon != initial.icon) {
            if (fields.icon.isEmpty()) remove.add("icon") else values["icon"] = JSONObject.quote(fields.icon)
        }
        if (fields.jvmModules != initial.jvmModules) {
            if (fields.jvmModules == null) remove.add("jvmModules")
            else values["jvmModules"] = fields.jvmModules.joinToString(", ", "[", "]") { JSONObject.quote(it) }
        }
        if (fields.pages != initial.pages) values["pages"] = entries(fields.pages)
        if (fields.endpoints != initial.endpoints) values["endpoints"] = entries(fields.endpoints)
        if (values.isEmpty() && remove.isEmpty()) return null
        val edits = mutableListOf<Pair<IntRange, String>>()
        var previous: IntRange? = null
        var firstKey = source.indexOf('"')
        for ((key, range) in ranges) {
            if (key in remove) {
                // Consume the following separator for each leading removal. Once a field
                // survives, consume preceding separators instead, even on adjacent removals.
                if (previous == null) {
                    val next = source.indexOf('"', range.last + 1)
                    edits.add((firstKey until next) to "")
                    firstKey = next
                    continue
                }
                edits.add((previous.last + 1..range.last) to "")
            } else values.remove(key)?.let { edits.add(range to it) }
            previous = range
        }
        if (values.isNotEmpty()) {
            // Append new optional fields before the closing whitespace.
            val at = ranges.values.last().last + 1
            val prefix = source.substring(source.indexOf('{') + 1, source.indexOf('"'))
            val separator = if ('\n' in prefix || '\r' in prefix) prefix else " "
            val extra = values.entries.joinToString("") { (key, value) -> ",$separator\"$key\": $value" }
            edits.add((at until at) to extra)
        }
        val start = edits.first().first.first
        val end = edits.last().first.last + 1
        val replacement = buildString {
            var cursor = start
            for ((range, value) in edits) {
                append(source, cursor, range.first)
                append(value)
                cursor = range.last + 1
            }
        }
        ProjectConfig.parse(source.replaceRange(start, end, replacement))
        return SettingsEdit(start, end - start, replacement)
    }
}

/** Only the editor adapter may apply the returned change, after validating the original revision. */
data class SettingsEdit(val start: Int, val length: Int, val replacement: String)
