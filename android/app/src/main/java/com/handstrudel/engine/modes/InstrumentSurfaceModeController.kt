package com.handstrudel.engine.modes

import com.handstrudel.engine.HandStrudelEngine
import com.handstrudel.instruments.surface.SurfaceHandPlay

// Owner: surfaces (docs/android-1.0.3-parity.md 1.2 "Hand play", 3.4). Port of
// `InstrumentSurfaceModeController` in `iOS/Engine/InstrumentSurfacePlayer.swift`. What each
// hand does to the player is decided by `instruments/surface/SurfaceHandPlay` (a plain class,
// tested on the JVM); this file only connects it to the engine.

/**
 * The active mode while a surface instrument is on stage (`HandStrudelEngine.activeMode`): each
 * tick it refreshes the player's music, turns each hand's pinch point into player contacts,
 * applies the instrument's gesture expressions, publishes the hand cursors and evaluates the
 * drum loops. Like iOS, the engine's tick still waits for the Strudel engine before running it.
 */
internal class InstrumentSurfaceModeController : ModeController {
    private val handPlay = SurfaceHandPlay()

    override fun tick(engine: HandStrudelEngine) {
        val player = engine.instrumentSurface
        val layout = player.layout ?: return
        val context = engine.instruments.musicContext
        if (player.context != context) player.context = context

        // iOS reads the screen size here; the renderer reports the stage it fills instead
        // (`InstrumentSurfacePlayer.setStage`), which is the same area: the stage is edge to edge.
        val tracker = engine.handTracker
        val videoAspect = tracker.videoWidth / maxOf(1.0, tracker.videoHeight)
        handPlay.tick(player, layout, engine.currentHands, videoAspect)
        engine.evaluateDrumLoopsIfChanged("instrument")
    }
}
