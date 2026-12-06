package com.handstrudel.ui.slots

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * Places in the stage and the control sheet where "Make an instrument" appears (1.0.3 #117,
 * seam D of docs/android-1.0.3-parity.md 3.5). Owner: ai, which fills the bodies by delegating
 * to its own files in `ui/studio/ai/`. The signatures are frozen: the callers
 * (`ui/studio/stage/Stage.kt`, `ui/studio/sheet/PlayTab.kt`) are already in place and must not
 * move.
 *
 * Every slot renders nothing when it has nothing to show and never throws. At the seams commit
 * [canMakeInstrument] is false, so the stage never shows the button or the panel.
 */
object AiSlots {
    /** 1.5 `canMakeInstrument` (iOS `AIInstrumentAvailability`). False until ai fills it. */
    @Composable
    fun canMakeInstrument(): Boolean = false

    /**
     * Stage top bar, before the Presets button: the sparkles button. Nothing when
     * [canMakeInstrument] is false. [open] is whether the panel is showing.
     */
    @Composable
    @Suppress("UNUSED_PARAMETER")
    fun MakeInstrumentButton(open: Boolean, onToggle: () -> Unit, modifier: Modifier = Modifier) {
    }

    /** Stage bottom: the panel, in place of the bottom controls while it is open. */
    @Composable
    @Suppress("UNUSED_PARAMETER")
    fun MakeInstrumentPanel(onClose: () -> Unit, modifier: Modifier = Modifier) {
    }

    /**
     * Play tab, Split and Scale modes, after `InstrumentSlots.WheelFilePicker`: the debug-only
     * "Make an instrument (AI)" toggle. Nothing in release builds.
     */
    @Composable
    fun ForceToggle() {
    }
}
