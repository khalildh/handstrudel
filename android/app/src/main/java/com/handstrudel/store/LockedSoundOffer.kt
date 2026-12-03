package com.handstrudel.store

import com.handstrudel.models.SoundSetup

/**
 * iOS `LockedSoundOffer` (`App/ContentView.swift`): the Pro unlock screen offered for a posted
 * sound the viewer cannot open yet, instead of a dead-end error (1.0.2 #105, seam S4).
 * Owner: store. Each offer is a new instance, so `StateFlow` shows a repeated offer again
 * (iOS gives every offer a fresh `id`).
 */
class LockedSoundOffer(val setup: SoundSetup) {
    val title: String get() = setup.instrumentName?.let { "Unlock $it" } ?: "Unlock this sound"
    val detail: String
        get() = "${setup.presetDetails}. This sound uses Pro: unlock every instrument, scale, and chord progression."
}
