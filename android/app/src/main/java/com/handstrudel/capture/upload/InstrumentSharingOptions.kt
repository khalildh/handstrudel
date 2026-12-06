package com.handstrudel.capture.upload

import com.handstrudel.instruments.PostedInstrument

// Owner: sharing (docs/android-1.0.3-parity.md 1.4 "Recording and posting", 3.6). Complete from
// the 1.0.3 seams commit. `ui/capture/PostComposerSheet.kt` holds one and passes its answers to
// the post; `SharingSlots.ComposerInstrumentToggles` edits it.

/**
 * The composer's two instrument switches (iOS `PostSharingOptions.shareInstrument` /
 * `allowRemixes`). Both start on. The instrument travels on its own: with or without the
 * playable preset, never inside it.
 */
data class InstrumentSharingOptions(
    /** "Share instrument: <name>" (iOS id `share-post-instrument`). */
    val shareInstrument: Boolean = true,
    /** "Allow remixes" (iOS id `allow-instrument-remixes`); only shown while [shareInstrument]. */
    val allowRemixes: Boolean = true,
) {
    /** iOS `sharedInstrument(_:)`: what the post carries. */
    fun sharedInstrument(played: PostedInstrument?): PostedInstrument? = if (shareInstrument) played else null

    /** The line under the switches. */
    val caption: String
        get() = when {
            !shareInstrument -> NOT_SHARED
            allowRemixes -> REMIXABLE
            else -> PLAY_ONLY
        }

    companion object {
        const val REMIXABLE = "Viewers can play, save and remix this instrument, with credit to you."
        const val PLAY_ONLY = "Viewers can play this instrument but not save or remix it."
        const val NOT_SHARED = "Your instrument won't be shared."

        /** The first switch's label. */
        fun shareLabel(played: PostedInstrument): String = "Share instrument: ${played.document.name}"
        const val ALLOW_REMIXES_LABEL = "Allow remixes"
    }
}
