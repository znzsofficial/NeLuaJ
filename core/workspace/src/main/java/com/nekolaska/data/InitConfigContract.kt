package com.nekolaska.data

import com.nekolaska.ktx.io.LuaAssignment
import com.nekolaska.ktx.io.LuaConfig
import com.nekolaska.ktx.io.LuaConfigParseException
import com.nekolaska.ktx.io.LuaConfigParser
import com.nekolaska.ktx.io.LuaLiteral
import com.nekolaska.ktx.io.decodeLuaUtf8
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.charset.CharacterCodingException

data class ProjectInitValues(
    val appName: String,
    val packageName: String,
    val versionName: String,
    val versionCode: Int,
    val debuggable: Boolean,
    val targetSDK: Int,
    val minSDK: Int,
    val theme: String,
    val userPermission: List<String>
)

data class InitConfigIssue(val key: String?, val line: Int, val column: Int, val message: String) {
    override fun toString(): String = buildString {
        append("init.lua")
        if (line > 0) append(':').append(line)
        if (column > 0) append(':').append(column)
        append(": ")
        if (key != null) append(key).append(": ")
        append(message)
    }
}

class InitConfigException(val issue: InitConfigIssue) : IllegalArgumentException(issue.toString())

enum class InitField(
    val key: String,
    internal val readValue: (ProjectInitValues) -> Any,
    val alias: String? = null
) {
    APP_NAME("app_name", ProjectInitValues::appName, "appname"),
    PACKAGE_NAME("package_name", ProjectInitValues::packageName),
    VERSION_NAME("ver_name", ProjectInitValues::versionName, "version_name"),
    VERSION_CODE("ver_code", ProjectInitValues::versionCode, "version_code"),
    MIN_SDK("min_sdk", ProjectInitValues::minSDK),
    TARGET_SDK("target_sdk", ProjectInitValues::targetSDK),
    DEBUG_MODE("debug_mode", ProjectInitValues::debuggable, "debugmode"),
    THEME("NeLuaJ_Theme", ProjectInitValues::theme, "theme"),
    PERMISSIONS("user_permission", ProjectInitValues::userPermission);

    internal fun active(config: LuaConfig): LuaAssignment? =
        config.assignment(key)?.takeUnless { it.value.literal == LuaLiteral.Nil }
            ?: alias?.let(config::assignment)?.takeUnless { it.value.literal == LuaLiteral.Nil }
}

/** Static init.lua values, validation, and safe updates for both App and Builder. */
object InitConfigContract {
    const val MAX_SOURCE_BYTES = 1024 * 1024

    private val asciiIdentifier = Regex("[A-Za-z][A-Za-z0-9_]*")
    private val permissionSegment = Regex("[A-Za-z_][A-Za-z0-9_]*")
    private val standardPermission = Regex("[A-Z][A-Z0-9_]*")
    private val javaReservedWords = setOf(
        "abstract", "assert", "boolean", "break", "byte", "case", "catch", "char", "class", "const",
        "continue", "default", "do", "double", "else", "enum", "extends", "final", "finally", "float",
        "for", "goto", "if", "implements", "import", "instanceof", "int", "interface", "long", "native",
        "new", "package", "private", "protected", "public", "return", "short", "static", "strictfp",
        "super", "switch", "synchronized", "this", "throw", "throws", "transient", "try", "void",
        "volatile", "while", "true", "false", "null", "_"
    )
    private const val androidPermissionPrefix = "android.permission."
    private val managedKeys = InitField.entries.flatMapTo(mutableSetOf()) { listOfNotNull(it.key, it.alias) }

    fun readSource(file: File): String {
        if (!file.isFile) throw IOException("Configuration file does not exist: ${file.absolutePath}")
        val tooLarge = "Configuration file exceeds 1 MiB: ${file.absolutePath}"
        if (file.length() > MAX_SOURCE_BYTES) throw IOException(tooLarge)
        val bytes = file.inputStream().use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer, 0, minOf(buffer.size, MAX_SOURCE_BYTES + 1 - output.size()))
                if (count < 0) break
                if (output.size() + count > MAX_SOURCE_BYTES) throw IOException(tooLarge)
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        }
        return try {
            decodeLuaUtf8(bytes)
        } catch (error: CharacterCodingException) {
            throw IOException("Configuration file is not valid UTF-8: ${file.absolutePath}", error)
        }
    }

    /** No settings defaults: an absent or computed field is not evidence of a conflict. */
    fun literalMetadata(raw: String): Map<String, String> {
        val syntax = parseSource(raw)
        fun literal(field: InitField) = field.active(syntax)?.value?.literal
        return buildMap {
            for (field in listOf(InitField.APP_NAME, InitField.PACKAGE_NAME, InitField.VERSION_NAME)) {
                when (val value = literal(field)) {
                    is LuaLiteral.StringValue -> put(field.key, value.value)
                    is LuaLiteral.NumberValue -> if (field == InitField.VERSION_NAME) put(field.key, value.raw)
                    else -> Unit
                }
            }
            literal(InitField.VERSION_CODE)?.asInt()?.let { put(InitField.VERSION_CODE.key, it.toString()) }
        }
    }

    fun read(raw: String, projectName: String): InitConfigDocument {
        val locations = InitConfigLocations(raw)
        val syntax = try {
            parseSource(raw)
        } catch (error: LuaConfigParseException) {
            throw InitConfigException(locations.issue(error.key, error.offset, error.message.orEmpty()))
        }

        fun fail(key: String, position: Int, message: String): Nothing =
            throw InitConfigException(locations.issue(key, position, message))

        val computed = syntax.assignments.firstOrNull {
            it.key in managedKeys && it.value.literal == LuaLiteral.Computed
        }
        if (computed != null) {
            fail(computed.key, computed.value.start, "Use a literal value for this field or edit it in source")
        }

        fun string(field: InitField, fallback: String, allowNumber: Boolean = false): String {
            val assignment = field.active(syntax) ?: return fallback
            val literal = assignment.value.literal
            if (literal is LuaLiteral.StringValue) return literal.value
            if (allowNumber && literal is LuaLiteral.NumberValue) return literal.raw
            val expected = if (allowNumber) "Expected a UTF-8 string or number literal" else "Expected a UTF-8 string literal"
            fail(assignment.key, assignment.value.start, expected)
        }

        fun int(field: InitField, fallback: Int): Int {
            val assignment = field.active(syntax) ?: return fallback
            return assignment.value.literal.asInt()
                ?: fail(assignment.key, assignment.value.start, "Expected an integer in the 32-bit signed range")
        }

        val debug = InitField.DEBUG_MODE.active(syntax)
        val debuggable = if (debug == null) false else {
            (debug.value.literal as? LuaLiteral.BooleanValue)?.value
                ?: fail(debug.key, debug.value.start, "Expected true or false")
        }

        val theme = InitField.THEME.active(syntax)?.let { assignment ->
            val legacy = assignment.key == InitField.THEME.alias
            val style = when (val literal = assignment.value.literal) {
                is LuaLiteral.StringValue -> literal.value
                is LuaLiteral.NumberValue -> if (legacy) literal.asInt()?.toString() else null
                else -> null
            }
            val expected = if (legacy) "Expected a style name or integer resource ID" else "Expected a style name string"
            style ?: fail(assignment.key, assignment.value.start, expected)
        } ?: "Theme_NeLuaJ_Material3"

        val permissions = InitField.PERMISSIONS.active(syntax)?.let { assignment ->
            val table = assignment.value.literal as? LuaLiteral.TableValue
                ?: fail(assignment.key, assignment.value.start, "Expected an array of permission strings")
            table.range.entries.map { entry ->
                if (entry.key != null) fail(assignment.key, entry.key.start, "Permissions must not have named or indexed keys")
                (entry.value.literal as? LuaLiteral.StringValue)?.value
                    ?: fail(assignment.key, entry.value.start, "Expected a permission string literal")
            }
        }.orEmpty()

        val values = ProjectInitValues(
            appName = string(InitField.APP_NAME, projectName),
            packageName = string(InitField.PACKAGE_NAME, ""),
            versionName = string(InitField.VERSION_NAME, "1.0", allowNumber = true),
            versionCode = int(InitField.VERSION_CODE, 100),
            debuggable = debuggable,
            targetSDK = int(InitField.TARGET_SDK, 29),
            minSDK = int(InitField.MIN_SDK, 21),
            theme = theme,
            userPermission = normalizedPermissions(permissions)
        )
        return InitConfigDocument(raw, projectName, syntax, locations, values)
    }

    private fun parseSource(raw: String): LuaConfig {
        if (raw.length > MAX_SOURCE_BYTES || raw.toByteArray(Charsets.UTF_8).size > MAX_SOURCE_BYTES) {
            throw LuaConfigParseException(0, null, "Configuration source exceeds 1 MiB")
        }
        if (!Charsets.UTF_8.newEncoder().canEncode(raw)) {
            throw LuaConfigParseException(0, null, "Configuration source is not valid UTF-8")
        }
        return LuaConfigParser.parse(raw, managedKeys)
    }

    fun normalizePermission(name: String): String? {
        val trimmed = name.trim()
        return when {
            trimmed.startsWith(androidPermissionPrefix) ->
                trimmed.removePrefix(androidPermissionPrefix).takeIf(standardPermission::matches)
            asciiIdentifier.matches(trimmed) -> trimmed.uppercase()
            '.' in trimmed && trimmed.splitToSequence('.').all(permissionSegment::matches) -> trimmed
            else -> null
        }
    }

    internal fun normalizedPermissions(permissions: List<String>): List<String> =
        permissions.map { normalizePermission(it) ?: it }.distinct()

    fun validate(values: ProjectInitValues): List<InitConfigIssue> =
        problems(values).map { InitConfigIssue(it.field.key, 0, 0, it.message) }

    fun validPackageName(value: String): Boolean = '.' in value &&
        value.splitToSequence('.').all { asciiIdentifier.matches(it) && it !in javaReservedWords }

    internal data class ValueProblem(val field: InitField, val message: String, val permission: String? = null)

    internal fun problems(values: ProjectInitValues): List<ValueProblem> = buildList {
        if (values.appName.isBlank() || '/' in values.appName || '\\' in values.appName) {
            add(ValueProblem(InitField.APP_NAME, "Enter an application name without path separators"))
        }
        if (!validPackageName(values.packageName)) {
            add(ValueProblem(InitField.PACKAGE_NAME, "Enter a dot-separated package name, such as com.example.app"))
        }
        if (values.versionName.isBlank()) add(ValueProblem(InitField.VERSION_NAME, "Enter a version name"))
        if (values.versionCode < 1) add(ValueProblem(InitField.VERSION_CODE, "Version code must be positive"))
        if (values.minSDK < 1) add(ValueProblem(InitField.MIN_SDK, "Minimum SDK must be positive"))
        if (values.targetSDK < 1) {
            add(ValueProblem(InitField.TARGET_SDK, "Target SDK must be positive"))
        } else if (values.targetSDK < values.minSDK) {
            add(ValueProblem(InitField.TARGET_SDK, "Target SDK must not be lower than minimum SDK"))
        }
        if (values.theme.isBlank()) add(ValueProblem(InitField.THEME, "Enter a theme name or resource ID"))
        values.userPermission.firstOrNull { normalizePermission(it) == null }?.let { permission ->
            add(ValueProblem(InitField.PERMISSIONS, "Invalid permission name: ${permission.take(96)}", permission))
        }
    }
}

class InitConfigDocument internal constructor(
    val source: String,
    private val projectName: String,
    private val syntax: LuaConfig,
    private val locations: InitConfigLocations,
    val values: ProjectInitValues
) {
    fun validationErrors(): List<InitConfigIssue> = validationErrors(values)

    private fun validationErrors(candidate: ProjectInitValues): List<InitConfigIssue> {
        val permissionTokens by lazy {
            val table = InitField.PERMISSIONS.active(syntax)?.value?.literal as? LuaLiteral.TableValue
            table?.range?.entries.orEmpty().associateBy { (it.value.literal as LuaLiteral.StringValue).value }
        }
        return InitConfigContract.problems(candidate).map { problem ->
            val field = problem.field
            val assignment = field.active(syntax)
            // Keep source positions only for values already in the document.
            val present = when {
                problem.permission != null -> permissionTokens[problem.permission]?.value
                field.readValue(candidate) == field.readValue(values) -> assignment?.value
                else -> null
            }
            val key = if (present == null) field.key else assignment?.key ?: field.key
            locations.issue(key, present?.start, problem.message)
        }
    }

    /** A valid no-op keeps this document; a change returns the verified document for the new source. */
    fun edit(next: ProjectInitValues): InitConfigDocument {
        val candidate = next.copy(userPermission = InitConfigContract.normalizedPermissions(next.userPermission))
        validationErrors(candidate).firstOrNull()?.let { throw InitConfigException(it) }
        if (candidate == values) return this

        val updated = InitConfigWriter.writeRanges(source, syntax, values, candidate)
        val reparsed = InitConfigContract.read(updated, projectName)
        val mismatch = InitField.entries.firstOrNull { it.readValue(reparsed.values) != it.readValue(candidate) }
        if (mismatch != null) {
            throw InitConfigException(reparsed.issue(mismatch, "The update did not produce the requested literal value"))
        }
        return reparsed
    }

    private fun issue(field: InitField, message: String): InitConfigIssue {
        val assignment = field.active(syntax)
        return locations.issue(assignment?.key ?: field.key, assignment?.value?.start, message)
    }
}

internal class InitConfigLocations(private val source: String) {
    private val firstColumn = if (source.startsWith('\uFEFF')) 1 else 0
    private val lineStarts by lazy {
        buildList {
            add(firstColumn)
            var index = firstColumn
            while (index < source.length) {
                val char = source[index++]
                if (char == '\r' || char == '\n') {
                    val next = source.getOrNull(index)
                    if ((next == '\r' || next == '\n') && char != next) index++
                    add(index)
                }
            }
        }
    }

    fun issue(key: String?, position: Int?, message: String): InitConfigIssue {
        if (position == null) return InitConfigIssue(key, 0, 0, message)
        val offset = position.coerceAtLeast(firstColumn)
        if (offset == firstColumn) return InitConfigIssue(key, 1, 1, message)
        val search = lineStarts.binarySearch(offset)
        val line = if (search >= 0) search else -search - 2
        return InitConfigIssue(key, line + 1, offset - lineStarts[line] + 1, message)
    }
}
