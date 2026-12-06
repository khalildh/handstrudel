package com.handstrudel.ai

import com.handstrudel.instruments.InstrumentSpec
import com.handstrudel.models.MusicKey
import com.handstrudel.models.Scale
import com.handstrudel.models.TextRules
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// Owner: ai (docs/android-1.0.3-parity.md 1.5, 2.5). Port of iOS `Models/AIInstrument.swift`.
//
// "Make an instrument": a prompt goes to the `generate-instrument` Edge Function (Claude, by
// Anthropic), which returns an instrument *file*. The file goes through `InstrumentSpec.load`
// like any bundled one and is drawn by the app's own code; nothing returned is executed.
//
// Generated instruments are structure only. Music the prompt implied ("in D minor", "slow")
// comes back separately as a [MusicSuggestion] the player can apply with one tap; it is never
// part of the instrument.

/** iOS `GeneratedInstrument`. */
data class GeneratedInstrument(
    /** The instrument, after the app's loader. */
    val spec: InstrumentSpec,
    /**
     * The instrument file exactly as the server sent it, keys sorted (keeps fields this version
     * of the app doesn't know, for saving and sharing). iOS keeps it as sorted-key `Data`.
     */
    val body: JsonObject,
    /** ok, repaired, or fallback (the closest built-in when generation failed). */
    val status: String,
    val suggestion: MusicSuggestion?,
    val quotaRemaining: Int?,
) {
    val isFallback: Boolean get() = status == "fallback"
}

/** iOS `MusicSuggestion`: music the prompt implied, offered separately from the instrument. */
data class MusicSuggestion(val key: String? = null, val scale: String? = null, val bpm: Int? = null) {
    /** The key, when it is a known `MusicKey` raw value ("Db", not "C#"). */
    val musicKey: MusicKey? get() = key?.let(MusicKey::fromRaw)

    /** The scale, when it is a built-in scale's raw value ("Minor", "Harmonic Minor"). */
    val builtInScale: Scale? get() = scale?.let { raw -> Scale.entries.firstOrNull { it.rawValue == raw } }

    /** "D Minor · 70 BPM" */
    val summary: String
        get() {
            val parts = mutableListOf<String>()
            val tonality = listOfNotNull(musicKey?.rawValue, builtInScale?.rawValue).joinToString(" ")
            if (tonality.isNotEmpty()) parts += tonality
            bpm?.let { parts += "$it BPM" }
            return parts.joinToString(" · ")
        }

    val isEmpty: Boolean get() = musicKey == null && builtInScale == null && bpm == null
}

/** iOS `AIInstrumentError`. [text] is iOS `errorDescription`. */
sealed class AIInstrumentError(val text: String) : Exception(text) {
    object SignInRequired : AIInstrumentError("Sign in to make instruments.")
    class QuotaExceeded(message: String) : AIInstrumentError(message)
    class PromptBlocked(message: String) : AIInstrumentError(message)
    class InvalidPrompt(message: String) : AIInstrumentError(message)
    object Unreachable : AIInstrumentError("Couldn't reach HandStrudel. Check your connection and try again.")
    class Server(message: String) : AIInstrumentError(message)

    /** Equatable like the Swift enum: same case and same message. */
    override fun equals(other: Any?): Boolean =
        other is AIInstrumentError && other::class == this::class && other.text == text

    override fun hashCode(): Int = 31 * this::class.hashCode() + text.hashCode()
    override fun toString(): String = "${this::class.simpleName}($text)"
}

/**
 * iOS `AIInstrumentRequest`: the prompt, plus for a refine the current instrument file (as the
 * server returned it) and the prompt that made it.
 */
data class AIInstrumentRequest(
    val prompt: String,
    val current: JsonObject? = null,
    val originalPrompt: String? = null,
) {
    /** The function's JSON body: `prompt`, then `current` and `original_prompt` only when set. */
    fun body(): JsonObject = buildJsonObject {
        put("prompt", prompt)
        current?.let { put("current", it) }
        originalPrompt?.let { put("original_prompt", it) }
    }

    fun encoded(): ByteArray = body().toString().toByteArray(Charsets.UTF_8)
}

/** iOS `MakeInstrumentPanel.promptLimit` and `cleanPrompt`. */
object AIInstrumentPrompt {
    const val PROMPT_LIMIT = 300

    /** Trimmed, then cut to [PROMPT_LIMIT] characters (grapheme clusters, like Swift's `prefix`). */
    fun cleanPrompt(text: String): String = TextRules.prefixGraphemes(text.trim(), PROMPT_LIMIT)
}

/** iOS `AIInstrumentExamples`: example prompts shown as chips. */
object AIInstrumentExamples {
    val prompts = listOf(
        "Huge zones I can hit without looking",
        "Chords on the right, glowing notes",
        "A calm wheel for slow, sad songs",
        "Arpeggio harp from the chord I hold",
    )
    val refinements = listOf("Bigger zones", "More glow", "Smaller rest hole", "Chords on the other side")
}

/** A JSON tree with every object's keys sorted (iOS `JSONSerialization` `.sortedKeys`). */
internal fun sortedKeys(element: JsonElement): JsonElement = when (element) {
    is JsonObject -> JsonObject(element.entries.sortedBy { it.key }.associateTo(LinkedHashMap()) { it.key to sortedKeys(it.value) })
    is JsonArray -> JsonArray(element.map(::sortedKeys))
    else -> element
}
