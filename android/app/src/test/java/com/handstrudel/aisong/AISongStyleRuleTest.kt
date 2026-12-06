package com.handstrudel.aisong

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The own-style rule, with the samples of the backend's `_shared/ai-songs/style_test.ts`. */
class AISongStyleRuleTest {
    private fun valid(input: String) = AISongStyleRule.validate(input)

    @Test fun collapsesWhitespaceAndTrims() {
        assertEquals("dreamy synth pop", valid("  dreamy \n\t synth   pop "))
        assertEquals(
            "lo-fi & jazz / 90s (warm) #1, it's ok! +more’s.",
            valid("lo-fi & jazz / 90s (warm) #1, it's ok! +more’s."),
        )
        assertEquals("a b", AISongStyleRule.normalize(" a 　b﻿"))
    }

    @Test fun whitespaceIsExactlyJavaScriptsSet() {
        // In JavaScript's \s (and trim): collapsed like a space.
        for (cp in listOf(0x09, 0x0A, 0x0B, 0x0C, 0x0D, 0x20, 0xA0, 0x1680, 0x2000, 0x200A, 0x2028, 0x2029, 0x202F, 0x205F, 0x3000, 0xFEFF)) {
            val text = "lo" + String(Character.toChars(cp)) + "fi"
            assertEquals("U+%04X".format(cp), "lo fi", valid(text))
        }
        // Not in it: the server keeps them, so its TEXT pattern refuses the style. So must we.
        for (cp in listOf(0x85, 0x1C, 0x1D, 0x1E, 0x1F, 0x200B, 0x180E)) {
            val text = "lo" + String(Character.toChars(cp)) + "fi"
            assertNull("U+%04X".format(cp), valid(text))
            assertNull("U+%04X at the end is not trimmed".format(cp), valid("lofi" + String(Character.toChars(cp))))
        }
    }

    @Test fun lengthIsThreeTo120CodePointsAfterCollapsing() {
        assertNull(valid("ab"))
        assertEquals("a b", valid("  a  b  "))
        assertNull(valid("  a   "))
        assertEquals("abc", valid("abc"))
        assertEquals("a".repeat(120), valid("a".repeat(120)))
        assertNull(valid("a".repeat(121)))
        // A combining mark is a code point of its own.
        assertEquals("ée", valid("ée"))
        assertNull(valid("é"))
        // Over 500 UTF-16 units as received is refused before collapsing.
        assertNull(valid("abc" + " ".repeat(498)))
        assertEquals("abc", valid("abc" + " ".repeat(497)))
        // Limits from the server.
        assertNull(AISongStyleRule.validate("abcd", min = 5, max = 10))
        assertNull(AISongStyleRule.validate("abcdefghijk", min = 5, max = 10))
    }

    @Test fun lettersOfAnyScriptDigitsAndTheListedPunctuation() {
        assertEquals("Ballade für Klavier", valid("Ballade für Klavier"))
        assertEquals("日本のポップ", valid("日本のポップ"))
        assertEquals("مزاج هادئ", valid("مزاج هادئ"))
        assertNull(valid("happy 🎹 piano"))
        assertNull(valid("see https://x.y"))
        assertNull(valid("cool_beat"))
        assertNull(valid("a\"quoted\" style"))
        assertNull(valid("50% faster"))
        assertNull(valid("<b>bold</b>"))
    }

    @Test fun theFieldStopsAtTheMaximum() {
        assertEquals("a".repeat(120), AISongStyleRule.clampInput("a".repeat(130)))
        val emoji = "🎹".repeat(121)
        assertEquals(120, AISongStyleRule.codePointCount(AISongStyleRule.clampInput(emoji)))
        assertEquals("short", AISongStyleRule.clampInput("short"))
    }
}
