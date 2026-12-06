package com.handstrudel.aisong

/**
 * The player's own style text, client side (docs/ai-songs.md 2.8; the server repeats it in
 * `_shared/ai-songs/style.ts`): whitespace runs collapse to one space, then trim; the result is
 * [min] to [max] Unicode code points of letters, combining marks, decimal digits, spaces and
 * `, . ' ’ - & / + # ( ) !`.
 */
object AISongStyleRule {
    const val DEFAULT_MIN = 3
    const val DEFAULT_MAX = 120
    const val INVALID_HINT = "Use 3 to 120 letters, numbers and simple punctuation."

    /** Longer input (UTF-16 units, as received) is refused before collapsing, like the server. */
    const val RAW_LIMIT = 500
    private const val PUNCTUATION = ",.'’-&/+#()!"

    /** Collapses whitespace (any Unicode whitespace, like JavaScript's `\s`) and trims. */
    fun normalize(text: String): String {
        val out = StringBuilder()
        var pendingSpace = false
        text.codePoints().forEach { cp ->
            if (isSpace(cp)) {
                pendingSpace = true
            } else {
                if (pendingSpace && out.isNotEmpty()) out.append(' ')
                pendingSpace = false
                out.appendCodePoint(cp)
            }
        }
        return out.toString()
    }

    fun codePointCount(text: String): Int = text.codePointCount(0, text.length)

    /** The normalized text when it is valid, else null. */
    fun validate(text: String, min: Int = DEFAULT_MIN, max: Int = DEFAULT_MAX): String? {
        if (text.length > RAW_LIMIT) return null
        val normalized = normalize(text)
        val count = codePointCount(normalized)
        if (count < min || count > max) return null
        var ok = true
        normalized.codePoints().forEach { cp -> if (!isAllowed(cp)) ok = false }
        return normalized.takeIf { ok }
    }

    /** The field stops accepting input at [max] code points (2.8). */
    fun clampInput(text: String, max: Int = DEFAULT_MAX): String {
        if (codePointCount(text) <= max) return text
        return text.substring(0, text.offsetByCodePoints(0, max))
    }

    private fun isAllowed(cp: Int): Boolean {
        if (cp == ' '.code) return true
        if (cp <= 0xFFFF && PUNCTUATION.indexOf(cp.toChar()) >= 0) return true
        return when (Character.getType(cp)) {
            Character.UPPERCASE_LETTER.toInt(), Character.LOWERCASE_LETTER.toInt(), Character.TITLECASE_LETTER.toInt(),
            Character.MODIFIER_LETTER.toInt(), Character.OTHER_LETTER.toInt(),
            Character.NON_SPACING_MARK.toInt(), Character.ENCLOSING_MARK.toInt(), Character.COMBINING_SPACING_MARK.toInt(),
            Character.DECIMAL_DIGIT_NUMBER.toInt(),
            -> true
            else -> false
        }
    }

    /**
     * Exactly JavaScript's `\s` and `String.prototype.trim` set (ECMAScript WhiteSpace and
     * LineTerminator), which `style.ts` uses: TAB, VT, FF, SP, NBSP, U+FEFF, every `Zs`
     * character, LF, CR, U+2028 and U+2029. Not U+001C…U+001F or U+0085, which Java's
     * `isWhitespace` would add and the server keeps (and then refuses).
     */
    internal fun isSpace(cp: Int): Boolean = when (cp) {
        0x09, 0x0B, 0x0C, 0x20, 0xA0, 0xFEFF, 0x0A, 0x0D, 0x2028, 0x2029 -> true
        else -> Character.getType(cp) == Character.SPACE_SEPARATOR.toInt()
    }
}
