package com.handstrudel.ui.slots

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.handstrudel.BuildConfig
import com.handstrudel.ai.AIInstruments
import com.handstrudel.app.LocalAppServices
import com.handstrudel.remote.RemoteKeys
import com.handstrudel.social.instruments.MyInstrumentsApi
import com.handstrudel.ui.studio.ai.MakeInstrumentAvailability
import com.handstrudel.ui.studio.ai.MakeInstrumentModel
import com.handstrudel.ui.studio.sheet.SheetToggle
import com.handstrudel.ui.theme.LocalStudioPalette
import com.handstrudel.ui.studio.ai.MakeInstrumentPanel as Panel

/**
 * Places in the stage and the control sheet where "Make an instrument" appears (1.0.3 #117,
 * seam D of docs/android-1.0.3-parity.md 3.5). Owner: ai, which fills the bodies by delegating
 * to its own files in `ui/studio/ai/`. The signatures are frozen: the callers
 * (`ui/studio/stage/Stage.kt`, `ui/studio/sheet/PlayTab.kt`) are already in place and must not
 * move.
 *
 * Every slot renders nothing when it has nothing to show and never throws. Everything sits
 * behind `ai_instruments.enabled` (default off) or, in debug builds, the forced toggle.
 */
object AiSlots {
    /** 1.5 `canMakeInstrument` (iOS `ContentView.canMakeInstrument`). */
    @Composable
    fun canMakeInstrument(): Boolean {
        val services = LocalAppServices.current
        val settings = AIInstruments.settings
        val mode by services.engine.mode.collectAsState()
        val capture by services.capture.state.collectAsState()
        val remote by RemoteKeys.values.collectAsState()
        // Collected so that flipping the debug toggle recomposes the stage.
        val force by settings.forceAIInstruments.collectAsState()
        val enabled = (BuildConfig.DEBUG && force) || settings.enabled(remote, BuildConfig.DEBUG)
        return MakeInstrumentAvailability.canMakeInstrument(enabled, mode, capture)
    }

    /**
     * Stage top bar, before the Presets button: the sparkles button. Nothing when
     * [canMakeInstrument] is false. [open] is whether the panel is showing.
     */
    @Composable
    fun MakeInstrumentButton(open: Boolean, onToggle: () -> Unit, modifier: Modifier = Modifier) {
        if (!canMakeInstrument()) return
        val palette = LocalStudioPalette.current
        Box(
            modifier.size(44.dp).clip(CircleShape)
                .background(if (open) palette.mediaAccent.copy(alpha = 0.6f) else Color.Black.copy(alpha = 0.4f))
                .clickable(onClick = onToggle)
                .testTag("make-instrument-button")
                .semantics { contentDescription = "Make an instrument" },
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Filled.AutoAwesome, null, tint = Color.White, modifier = Modifier.size(19.dp))
        }
    }

    /** Stage bottom: the panel, in place of the bottom controls while it is open. */
    @Composable
    fun MakeInstrumentPanel(onClose: () -> Unit, modifier: Modifier = Modifier) {
        val services = LocalAppServices.current
        val engine = services.engine
        // iOS `@ObservedObject var myInstruments: MyInstrumentsStore = .shared`; with sharing's
        // store absent the panel still makes and plays instruments, and Save shows its error.
        val myInstruments = remember { MyInstrumentsApi.current }
        // Fresh state each time the panel appears (iOS `@State`); consent is read from storage.
        val model = remember {
            MakeInstrumentModel(
                generator = AIInstruments.generator,
                myInstruments = myInstruments,
                engine = MakeInstrumentModel.Engine.of(engine),
                hasProAccess = { services.store.hasProAccess },
                settings = AIInstruments.settings,
                scope = AIInstruments.scope,
            )
        }
        val items by myInstruments.items.collectAsState()
        // `wheelInstrument` follows the custom instrument and the mode.
        val custom by engine.customInstrument.collectAsState()
        val mode by engine.mode.collectAsState()
        val highlighted = remember(custom, mode) { engine.wheelInstrument.id }
        Panel(model = model, myInstruments = items, highlightedId = highlighted, onClose = onClose, modifier = modifier)
    }

    /**
     * Play tab, chord-family modes, after `InstrumentSlots.WheelFilePicker`: the debug-only
     * "Make an instrument (AI)" toggle. Nothing in release builds. (iOS shows it in every mode of
     * that section, `#if DEBUG`.)
     */
    @Composable
    fun ForceToggle() {
        if (!BuildConfig.DEBUG) return
        val settings = AIInstruments.settings
        val force by settings.forceAIInstruments.collectAsState()
        SheetToggle("Make an instrument (AI)", force, Modifier.testTag("force-ai-instruments")) {
            settings.setForceAIInstruments(it)
        }
    }
}
