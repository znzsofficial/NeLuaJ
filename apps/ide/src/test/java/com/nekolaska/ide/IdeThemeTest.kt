package com.nekolaska.ide

import com.nekolaska.ide.IdeTheme.Palette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.pow

class IdeThemeTest {
    @Test fun codePaletteDefaultsToTheCurrentThemeAndKeepsExplicitChoices() {
        assertEquals(EditorPalette.THEME, EditorPalette.resolve(null))
        assertEquals(EditorPalette.THEME, EditorPalette.resolve("unknown"))
        for (palette in EditorPalette.entries) assertEquals(palette, EditorPalette.resolve(palette.key))
    }

    @Test fun systemFallsBackToBlueAndExplicitChoicesSurviveCapabilityChanges() {
        for (key in listOf("system", null, "unknown")) {
            assertEquals(Palette.SYSTEM, IdeTheme.resolve(key, true))
            assertEquals(Palette.BLUE, IdeTheme.resolve(key, false))
        }
        for (choice in Palette.entries.filter { it != Palette.SYSTEM }) {
            assertEquals(choice, IdeTheme.resolve(choice.key, false))
            assertEquals(choice, IdeTheme.resolve(choice.key, true))
        }
    }

    @Test fun modesHaveDistinctNightPoliciesAndPresetKeysDoNotCollide() {
        val modes = IdeTheme.Mode.entries
        assertEquals(listOf("浅色", "深色", "系统"), modes.map { it.label })
        assertEquals(3, modes.map { it.night }.distinct().size)
        assertEquals(Palette.entries.size, Palette.entries.map { it.key }.distinct().size)
    }

    @Test fun everyPresetKeepsReadableTextInBothModes() {
        val root = listOf(File("apps/ide"), File(".")).first { it.resolve("src/main/res/values/colors.xml").isFile }
        val entry = Regex("""<color name="(\w+)">#([A-Fa-f0-9]{6})</color>""")
        for (mode in listOf("values", "values-night")) {
            val xml = root.resolve("src/main/res/$mode/colors.xml").readText()
            val colors = entry.findAll(xml).associate { it.groupValues[1] to it.groupValues[2].toInt(16) }
            fun readable(foreground: String, background: String, minimum: Double = 4.5) {
                val a = luminance(colors.getValue(foreground)) + 0.05
                val b = luminance(colors.getValue(background)) + 0.05
                assertTrue("$mode $foreground on $background", maxOf(a, b) / minOf(a, b) >= minimum)
            }
            val accents = colors.keys.filter { it.startsWith("primary") }
            assertEquals(Palette.entries.size - 1, accents.size)
            for (accent in accents) readable("on_primary", accent)
            for (surface in listOf("base", "paper", "muted"))
                for (text in accents + listOf("ink", "subtle", "error_ink")) readable(text, surface)
            for (text in listOf("code_string", "code_keyword", "code_comment", "code_number"))
                readable(text, "paper")
            for (text in listOf("pine_ink", "primary_teal", "primary_violet", "code_string", "pine_comment", "primary_rose"))
                readable(text, "pine_paper")
            for (text in listOf("amber_ink", "code_string", "primary_rose", "primary_teal", "amber_comment", "code_number"))
                readable(text, "amber_paper")
            for (role in listOf("ink", "accent", "keyword", "string", "comment", "number"))
                readable("contrast_$role", "contrast_paper", 7.0)
        }
    }

    private fun luminance(rgb: Int): Double {
        fun channel(shift: Int): Double {
            val value = ((rgb shr shift) and 255) / 255.0
            return if (value <= 0.04045) value / 12.92 else ((value + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
    }
}
