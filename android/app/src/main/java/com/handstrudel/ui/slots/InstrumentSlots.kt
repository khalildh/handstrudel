package com.handstrudel.ui.slots

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.sp
import com.handstrudel.BuildConfig
import com.handstrudel.app.LocalAppServices
import com.handstrudel.engine.StudioMode
import com.handstrudel.remote.RemoteKeys
import com.handstrudel.ui.studio.instruments.InstrumentFilePicker
import com.handstrudel.ui.studio.instruments.InstrumentFilePickerRow
import com.handstrudel.ui.studio.instruments.InstrumentSurfaceView
import com.handstrudel.ui.theme.LocalStudioPalette

/**
 * Places in the stage and the control sheet where the format 2 surface and the instrument picker
 * appear (1.0.3 #122, seam D of docs/android-1.0.3-parity.md 3.5). Owner: surfaces, which fills
 * the bodies by delegating to its own files in `ui/studio/instruments/`. The signatures are
 * frozen: the callers (`ui/studio/stage/Stage.kt`, `ui/studio/sheet/PlayTab.kt`) are already in
 * place and must not move.
 *
 * Every slot renders nothing when it has nothing to show, reads what it needs from
 * `LocalAppServices` (the engine's `customInstrument` and `instrumentSurface`),
 * `InstalledInstruments` and `RemoteKeys`, and never throws.
 */
object InstrumentSlots {
    /**
     * Stage: the surface renderer and its touch layer, composed over the stage only while
     * `engine.surfaceInstrument != null` (the caller checks). The mode under a surface is always
     * Melodic, whose own chrome the stage hides. [enabled] is the stage's `touchEnabled`.
     */
    @Composable
    fun Surface(enabled: Boolean, modifier: Modifier = Modifier) {
        // Null on an engine without a surface player (fakes): nothing to draw.
        val player = LocalAppServices.current.engine.instrumentSurface ?: return
        InstrumentSurfaceView(player, enabled, modifier)
    }

    /**
     * Play tab, top of the mode section: "Plays in your key, scale, chords and sound." and the
     * picker, only with a surface instrument on stage.
     */
    @Composable
    fun SurfaceSection() {
        val engine = LocalAppServices.current.engine
        val mode by engine.mode.collectAsState()
        val custom by engine.customInstrument.collectAsState()
        val onSurface = custom?.isSurfaceInstrument == true
        if (!showsPicker(mode, onSurface) || !onSurface) return
        Text(InstrumentFilePicker.SURFACE_LINE, fontSize = 13.sp, color = LocalStudioPalette.current.muted)
        InstrumentFilePickerRow()
    }

    /**
     * Play tab, Split and Scale modes, after "Swap hands": the "Instrument file" row. Nothing
     * unless the picker is visible (1.2 "Instrument picker").
     */
    @Composable
    fun WheelFilePicker(mode: StudioMode) {
        val custom by LocalAppServices.current.engine.customInstrument.collectAsState()
        if (!showsPicker(mode, onSurface = custom?.isSurfaceInstrument == true)) return
        InstrumentFilePickerRow()
    }

    /**
     * iOS `showsInstrumentFilePicker`: debug builds always list the instrument files; release
     * builds only when `instruments.surfaces_enabled` is on. Off when remote config was never
     * fetched (the key's default).
     */
    @Composable
    private fun showsPicker(mode: StudioMode, onSurface: Boolean): Boolean {
        val remote by RemoteKeys.values.collectAsState()
        val filesVisible = InstrumentFilePicker.filesVisible(BuildConfig.DEBUG, remote.instrumentSurfacesEnabled)
        return InstrumentFilePicker.showsPicker(filesVisible, mode, onSurface)
    }
}
