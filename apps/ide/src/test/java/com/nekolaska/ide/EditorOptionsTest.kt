package com.nekolaska.ide

import com.nekolaska.ide.EditorOption.*
import org.junit.Assert.*
import org.junit.Test

class EditorOptionsTest {
    @Test fun stepperRespectsDiscreteChoicesAndExistingValues() {
        assertEquals(15, EditorOptions(emptyMap<String, Int>())[SIZE])
        val options = EditorOptions(mapOf("size" to 16, "width" to 7))
        assertEquals(16, options[SIZE])
        assertEquals(7, options[WIDTH])
        for (option in EditorOption.entries) for ((i, value) in option.choices.withIndex()) {
            options[option] = value
            assertEquals(option.choices.getOrNull(i - 1), options.adjacent(option, -1))
            assertEquals(option.choices.getOrNull(i + 1), options.adjacent(option, 1))
        }
    }

    @Test fun automaticCompletionIsIndependentOfLegacyDiagnostics() {
        assertTrue(EditorOptions(mapOf("suggest" to false)).enabled(AUTO_COMPLETION))
        val options = EditorOptions(mapOf("autoCompletion" to false, "advice" to 2))
        assertFalse(options.enabled(AUTO_COMPLETION))
        assertEquals(2, options[ADVICE])
        options.reset(EditorGroup.ANALYSIS)
        assertTrue(options.enabled(AUTO_COMPLETION))
    }

    @Test fun existingPreferencesKeepTheirValuesAndDiagnosticLevelMigrates() {
        val saved = mapOf("size" to 19, "numbers" to false, "suggest" to false, "width" to 2, "tabs" to true)
        val options = EditorOptions(saved)
        assertEquals(19, options[SIZE])
        assertEquals(2, options[WIDTH])
        assertTrue(options.enabled(TABS))
        assertFalse(options.enabled(NUMBERS))
        assertEquals(0, options[ADVICE])
        assertEquals(1, EditorOptions(saved + ("advice" to 1))[ADVICE])
        assertEquals(2, EditorOptions(saved + ("suggest" to true))[ADVICE])
    }

    @Test fun invalidSettingsFallBackToActualDefaults() {
        val options = EditorOptions(mapOf("width" to -10, "size" to "24", "delay" to 1, "advice" to 10))
        val keys = mutableSetOf<String>()
        for (option in EditorOption.values()) {
            assertTrue(keys.add(option.key))
            assertEquals(option.initial, options[option])
            if (option.choices.isNotEmpty()) assertTrue(option.initial in option.choices)
        }
        assertThrows(IllegalArgumentException::class.java) { options[DELAY] = 0 }
    }

    @Test fun resetOnlyChangesOneGroupAndPreviewReflectsDraft() {
        val options = EditorOptions(mapOf("spaces" to true, "width" to 2, "numbers" to false, "delay" to 90))
        assertTrue(options.sample().contains("\n··return"))
        options[TABS] = 1
        assertTrue(options.sample().contains("\n→ return"))
        options.reset(EditorGroup.INPUT)
        assertTrue(options.sample().contains("\n····return"))
        assertEquals(90, options[DELAY])
        assertFalse(options.enabled(NUMBERS))
    }
}
