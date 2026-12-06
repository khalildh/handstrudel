package com.handstrudel.aisong

import com.handstrudel.capture.drafts.RecordingDraft

/**
 * Which takes can be turned into an AI song (docs/ai-songs.md 2.4), evaluated in the table's
 * order when the entry button is tapped. Android has no jam, so row 6 does not exist here.
 * Pure: the caller says whether the take has an audio track and how long the export will be.
 */
object AISongEligibility {
    sealed interface Result {
        data object Allowed : Result
        data class Blocked(val message: String) : Result
    }

    /** `(trimEnd − trimStart) × outputScale`: half-speed takes play back at half their captured length. */
    fun outputSeconds(trimStart: Double, trimEnd: Double, outputScale: Double): Double = (trimEnd - trimStart) * outputScale

    fun evaluate(draft: RecordingDraft, hasAudioTrack: Boolean, outputSeconds: Double, source: AISongSourceSpec?): Result {
        if (!hasAudioTrack) return Result.Blocked(AISongText.NO_AUDIO)
        val microphone = draft.includesMicrophone ?: return Result.Blocked(AISongText.UNKNOWN_MIC)
        if (draft.mode == "learn") return Result.Blocked(AISongText.LEARN)
        if (draft.backingCredit != null) return Result.Blocked(AISongText.PLAY_ALONG)
        if (microphone) return Result.Blocked(AISongText.MICROPHONE)
        if (source != null) {
            if (outputSeconds < source.minSeconds) return Result.Blocked(AISongText.tooShort(source.minSeconds))
            if (outputSeconds > source.maxSeconds + 1) return Result.Blocked(AISongText.tooLong(source.maxSeconds))
        }
        return Result.Allowed
    }
}
