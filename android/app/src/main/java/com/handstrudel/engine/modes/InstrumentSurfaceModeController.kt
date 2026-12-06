package com.handstrudel.engine.modes

import com.handstrudel.engine.HandStrudelEngine

// Owner: surfaces (docs/android-1.0.3-parity.md 1.2 "Hand play", 3.4). Created by the 1.0.3
// seams commit as a stub. Surfaces ports `InstrumentSurfaceModeController` of
// `iOS/Engine/InstrumentSurfacePlayer.swift` here: each tick it refreshes the player's music
// context, turns each hand's pinch point into player contacts, applies gesture expressions,
// publishes the hand cursors and evaluates the drum loops.

/**
 * The active mode while a surface instrument is on stage (`HandStrudelEngine.activeMode`).
 * Like iOS, the engine's tick still waits for the Strudel engine before running it.
 */
internal class InstrumentSurfaceModeController : ModeController {
    override fun tick(engine: HandStrudelEngine) = Unit
}
