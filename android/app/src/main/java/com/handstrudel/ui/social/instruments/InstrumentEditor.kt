package com.handstrudel.ui.social.instruments

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.handstrudel.instruments.InstrumentDocument
import com.handstrudel.instruments.InstrumentSpec
import com.handstrudel.instruments.PlayInstrumentRequest
import com.handstrudel.social.instruments.MyInstrument
import com.handstrudel.social.instruments.MyInstrumentsStore
import com.handstrudel.ui.social.ProfileActionButton
import com.handstrudel.ui.social.SocialMaterialTheme
import com.handstrudel.ui.studio.common.StudioSheet
import com.handstrudel.ui.theme.IosSlider
import com.handstrudel.ui.theme.IosSwitch
import com.handstrudel.ui.theme.LocalStudioPalette
import kotlinx.serialization.json.JsonPrimitive
import java.util.UUID
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.sign

// Owner: sharing (docs/android-1.0.3-parity.md 1.4 "Editor"). iOS `InstrumentEditorView` in
// `Social/InstrumentViews.swift`.

/** The editor's pure part: iOS `InstrumentEditorView.apply()` without the store. */
object InstrumentEditorLogic {
    /** The editor's starting values from a kept instrument (iOS `fill()`). */
    data class Fields(
        val name: String,
        val chordsOnRight: Boolean,
        val octaveBand: Boolean,
        val radius: Double,
        val restRadius: Double,
    ) {
        companion object {
            fun of(spec: InstrumentSpec) = Fields(
                name = spec.name,
                chordsOnRight = spec.chords.side == InstrumentSpec.Side.RIGHT,
                octaveBand = spec.notes.octaveBand,
                radius = spec.surface.radius,
                restRadius = spec.surface.restRadius,
            )
        }
    }

    /** Swift `(value * 100).rounded() / 100`: two decimals, half away from zero. */
    fun roundTwo(value: Double): Double = sign(value) * floor(abs(value) * 100 + 0.5) / 100

    /**
     * Applies the five fields with `setting(path, value)`, each validated like any received file:
     * `name`, `chords.side`, `notes.octave_band`, `surface.radius`, `surface.rest_radius` (both radii
     * rounded to two decimals). Unknown fields are kept. Throws `InstrumentLoadException` when the
     * loader refuses the result.
     */
    fun editedDocument(
        document: InstrumentDocument,
        name: String,
        chordsOnRight: Boolean,
        octaveBand: Boolean,
        radius: Double,
        restRadius: Double,
    ): InstrumentDocument = document
        .setting(listOf("name"), JsonPrimitive(name))
        .setting(listOf("chords", "side"), JsonPrimitive(if (chordsOnRight) "right" else "left"))
        .setting(listOf("notes", "octave_band"), JsonPrimitive(octaveBand))
        .setting(listOf("surface", "radius"), JsonPrimitive(roundTwo(radius)))
        .setting(listOf("surface", "rest_radius"), JsonPrimitive(roundTwo(restRadius)))

    fun editedDocument(document: InstrumentDocument, fields: Fields): InstrumentDocument =
        editedDocument(document, fields.name, fields.chordsOnRight, fields.octaveBand, fields.radius, fields.restRadius)

    /** The line under the name for a remix with a known source. */
    fun remixLine(item: MyInstrument): String? =
        item.sourceUsername?.takeIf { item.kind == MyInstrument.Kind.REMIXED }?.let { "Remix of @$it's instrument" }
}

/**
 * Edit a remix or other instrument you own (iOS `InstrumentEditorView`, titled "Edit instrument"
 * or "Remix"). Only the structure changes; the sound stays whatever the player has chosen. The
 * result is validated like any received file. Wheel fields only, as on iOS.
 *
 * [onPlay] plays the edited copy (iOS sends a `PlayInstrumentRequest`); null hides "Play" (a post
 * sheet opened without a start handoff, docs/android-1.0.3-parity.md 0.2).
 */
@Composable
fun InstrumentEditor(
    store: MyInstrumentsStore,
    itemId: UUID,
    title: String,
    onDismiss: () -> Unit,
    onPlay: ((PlayInstrumentRequest) -> Unit)?,
) {
    val items by store.items.collectAsState()
    val item = items.firstOrNull { it.id == itemId }
    val start = remember(itemId) { item?.let { InstrumentEditorLogic.Fields.of(it.document.spec) } }
    var name by rememberSaveable(itemId) { mutableStateOf(start?.name ?: "") }
    var chordsOnRight by rememberSaveable(itemId) { mutableStateOf(start?.chordsOnRight ?: false) }
    var octaveBand by rememberSaveable(itemId) { mutableStateOf(start?.octaveBand ?: true) }
    var radius by rememberSaveable(itemId) { mutableDoubleStateOf(start?.radius ?: 1.0) }
    var restRadius by rememberSaveable(itemId) { mutableDoubleStateOf(start?.restRadius ?: 0.36) }
    var failure by remember { mutableStateOf<String?>(null) }

    /** iOS `apply()`: save the edits; returns the saved file. */
    fun apply(): InstrumentDocument? {
        val current = item ?: return null
        return try {
            val document = InstrumentEditorLogic.editedDocument(current.document, name, chordsOnRight, octaveBand, radius, restRadius)
            store.update(current.id, document)
            store.syncInBackground()
            document
        } catch (e: Exception) {
            failure = e.message
            null
        }
    }

    StudioSheet(
        title = title,
        onDismiss = onDismiss,
        trailingAction = "Save" to { if (apply() != null) onDismiss() },
        trailingTag = "save-edited-instrument",
    ) {
        val p = LocalStudioPalette.current
        if (item == null) return@StudioSheet
        SocialMaterialTheme {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                OutlinedTextField(
                    value = name, onValueChange = { name = it }, singleLine = true,
                    placeholder = { Text("Name") }, label = { Text("Name") },
                    modifier = Modifier.fillMaxWidth().testTag("instrument-editor-name"),
                )
                InstrumentEditorLogic.remixLine(item)?.let { Text(it, color = p.muted, fontSize = 13.sp) }

                Text("LAYOUT", color = p.muted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Chords on", color = p.ink, fontSize = 16.sp, modifier = Modifier.weight(1f))
                    SideChoice("Left", !chordsOnRight) { chordsOnRight = false }
                    Spacer(Modifier.width(6.dp))
                    SideChoice("Right", chordsOnRight) { chordsOnRight = true }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Octave rim on notes", color = p.ink, fontSize = 16.sp, modifier = Modifier.weight(1f))
                    IosSwitch(octaveBand, { octaveBand = it })
                }
                LabeledSlider("Wheel size", radius, InstrumentSpec.SplitWheel.RADIUS_RANGE) { radius = it }
                LabeledSlider("Rest hole", restRadius, InstrumentSpec.SplitWheel.REST_RADIUS_RANGE) { restRadius = it }
                failure?.let { Text(it, color = p.recording, fontSize = 13.sp) }
                if (onPlay != null) {
                    ProfileActionButton(
                        "Play",
                        onClick = {
                            val document = apply() ?: return@ProfileActionButton
                            onPlay(PlayInstrumentRequest(document, item.sourceVideoId, null))
                        },
                        icon = Icons.Filled.PlayArrow,
                        modifier = Modifier.fillMaxWidth().testTag("play-edited-instrument"),
                    )
                }
            }
        }
    }
}

@Composable
private fun SideChoice(label: String, selected: Boolean, onSelect: () -> Unit) {
    val p = LocalStudioPalette.current
    val shape = RoundedCornerShape(9.dp)
    Text(
        label,
        color = if (selected) p.onAccent else p.ink,
        fontSize = 14.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.clip(shape)
            .background(if (selected) p.accent else p.surface)
            .border(1.dp, p.border, shape)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
            .heightIn(min = 36.dp)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    )
}

@Composable
private fun LabeledSlider(label: String, value: Double, range: ClosedFloatingPointRange<Double>, onChange: (Double) -> Unit) {
    val p = LocalStudioPalette.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = p.ink, fontSize = 16.sp, modifier = Modifier.width(110.dp))
        IosSlider(
            value = value.toFloat(),
            onValueChange = { onChange(it.toDouble()) },
            valueRange = range.start.toFloat()..range.endInclusive.toFloat(),
            modifier = Modifier.weight(1f),
        )
    }
}
