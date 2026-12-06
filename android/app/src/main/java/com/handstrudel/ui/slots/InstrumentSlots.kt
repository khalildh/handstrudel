package com.handstrudel.ui.slots

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.handstrudel.engine.StudioMode

/**
 * Places in the stage and the control sheet where the format 2 surface and the instrument picker
 * appear (1.0.3 #122, seam D of docs/android-1.0.3-parity.md 3.5). Owner: surfaces, which fills
 * the bodies by delegating to its own files in `ui/studio/instruments/`. The signatures are
 * frozen: the callers (`ui/studio/stage/Stage.kt`, `ui/studio/sheet/PlayTab.kt`) are already in
 * place and must not move.
 *
 * Every slot renders nothing when it has nothing to show, reads what it needs from
 * `LocalAppServices` (the engine's `customInstrument` and `instrumentSurface`),
 * `InstalledInstruments` and `RemoteKeys`, and never throws. Empty at the seams commit.
 */
object InstrumentSlots {
    /**
     * Stage: the surface renderer and its touch layer, composed over the stage only while
     * `engine.surfaceInstrument != null` (the caller checks). The mode under a surface is always
     * Melodic, whose own chrome the stage hides. [enabled] is the stage's `touchEnabled`.
     */
    @Composable
    @Suppress("UNUSED_PARAMETER")
    fun Surface(enabled: Boolean, modifier: Modifier = Modifier) {
    }

    /**
     * Play tab, top of the mode section: "Plays in your key, scale, chords and sound." and the
     * picker, only with a surface instrument on stage.
     */
    @Composable
    fun SurfaceSection() {
    }

    /**
     * Play tab, Split and Scale modes, after "Swap hands": the "Instrument file" row. Nothing
     * unless the picker is visible (1.2 "Instrument picker").
     */
    @Composable
    @Suppress("UNUSED_PARAMETER")
    fun WheelFilePicker(mode: StudioMode) {
    }
}
