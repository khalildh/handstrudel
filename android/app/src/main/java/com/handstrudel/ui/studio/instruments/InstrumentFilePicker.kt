package com.handstrudel.ui.studio.instruments

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.handstrudel.app.LocalAppServices
import com.handstrudel.engine.StudioMode
import com.handstrudel.instruments.InstalledInstruments
import com.handstrudel.instruments.InstrumentSpec
import com.handstrudel.instruments.KeptInstrument
import com.handstrudel.ui.theme.LocalStudioPalette
import com.handstrudel.ui.theme.StudioFonts
import com.handstrudel.ui.theme.StudioIcons

// Owner: surfaces (docs/android-1.0.3-parity.md 1.2 "Instrument picker"). Port of
// `instrumentFilesVisible`, `showsInstrumentFilePicker`, `surfaceOrder`, `surfaceTitle` and
// `instrumentFilePicker` in `iOS/App/ControlSheetView.swift`. What the menu lists and when the
// row shows are plain functions (`InstrumentFilePickerTest`); the composable only draws them.

/** What the "Instrument file" menu lists, and when the control sheet shows it. */
object InstrumentFilePicker {
    const val ROW_LABEL = "Instrument file"
    const val ROW_TAG = "instrument-file-picker"
    const val MINE_TITLE = "My instruments"

    /** The control sheet's line above the picker while a surface instrument is on stage. */
    const val SURFACE_LINE = "Plays in your key, scale, chords and sound."

    /** iOS `surfaceOrder`: the order of the menu's sections. A surface type not listed here is not shown. */
    val SURFACE_ORDER = listOf("split_wheel", "radial", "grid", "keys", "strips", "pads", "arc", "orbs")

    /** iOS `surfaceTitle(_:)`. */
    fun surfaceTitle(type: String): String = when (type) {
        "split_wheel" -> "Wheels"
        "radial" -> "Radial"
        "grid" -> "Grids"
        "keys" -> "Keys"
        "strips" -> "Strips"
        "pads" -> "Pads"
        "arc" -> "Arcs"
        "orbs" -> "Orbs"
        else -> type
    }

    /** What choosing an item plays. */
    sealed interface Target {
        /** A bundled or catalogue instrument: `engine.playInstrument(spec)`. */
        data class Installed(val spec: InstrumentSpec) : Target

        /** One of My instruments: `engine.playInstrument(document, sourceVideoId)`. */
        data class Mine(val item: KeptInstrument) : Target
    }

    /**
     * One menu item. [checked] marks the instrument on stage; [madeWithAI] items show the
     * sparkles icon (their [label] already ends in " (Made with AI)").
     */
    data class Item(
        val id: String,
        val label: String,
        val checked: Boolean,
        val madeWithAI: Boolean,
        val target: Target,
    ) {
        /** iOS `instrument-file-<id>`. */
        val tag: String get() = "instrument-file-$id"
    }

    data class Section(val title: String, val items: List<Item>)

    /**
     * The menu: [all] (iOS `InstrumentCatalog.shared.all`) grouped by surface type in
     * [SURFACE_ORDER], only the groups that have instruments, then "My instruments" when [mine]
     * is not empty. [currentId] is `engine.wheelInstrument.id`.
     */
    fun pickerSections(all: List<InstrumentSpec>, mine: List<KeptInstrument>, currentId: String): List<Section> {
        val sections = ArrayList<Section>()
        for (type in SURFACE_ORDER) {
            val group = all.filter { it.surfaceType == type }
            if (group.isEmpty()) continue
            sections += Section(
                surfaceTitle(type),
                group.map { Item(it.id, it.name, checked = it.id == currentId, madeWithAI = false, target = Target.Installed(it)) },
            )
        }
        if (mine.isNotEmpty()) {
            sections += Section(
                MINE_TITLE,
                mine.map { item ->
                    val id = item.document.spec.id
                    val checked = id == currentId
                    // iOS: the checkmark replaces the "Made with AI" label and its icon.
                    val madeWithAI = !checked && item.document.isAIGenerated
                    Item(
                        id = id,
                        label = if (madeWithAI) "${item.name} (Made with AI)" else item.name,
                        checked = checked,
                        madeWithAI = madeWithAI,
                        target = Target.Mine(item),
                    )
                },
            )
        }
        return sections
    }

    /**
     * iOS `instrumentFilesVisible`: debug builds always; release builds only when the remote key
     * `instruments.surfaces_enabled` is on.
     */
    fun filesVisible(debug: Boolean, surfacesEnabled: Boolean): Boolean = debug || surfacesEnabled

    /** iOS `showsInstrumentFilePicker`. */
    fun showsPicker(filesVisible: Boolean, mode: StudioMode, onSurface: Boolean): Boolean =
        filesVisible && (mode == StudioMode.SPLIT || mode == StudioMode.SCALE || onSurface)
}

/**
 * iOS `instrumentFilePicker`: the control sheet's "Instrument file" row. The button shows the
 * instrument on stage and opens a menu of every instrument the app can play.
 */
@Composable
internal fun InstrumentFilePickerRow(modifier: Modifier = Modifier) {
    val engine = LocalAppServices.current.engine
    val palette = LocalStudioPalette.current
    // `wheelInstrument` follows these two; reading them here redraws the row when either changes.
    val custom by engine.customInstrument.collectAsState()
    val mode by engine.mode.collectAsState()
    val all by InstalledInstruments.all.collectAsState()
    val mine by InstalledInstruments.mine.collectAsState()
    val current = remember(custom, mode) { engine.wheelInstrument }
    var open by remember { mutableStateOf(false) }

    Row(modifier.fillMaxWidth().heightIn(min = 31.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            InstrumentFilePicker.ROW_LABEL,
            fontSize = 11.5.sp, fontWeight = FontWeight.Medium, fontFamily = StudioFonts.Rounded,
            color = palette.ink.copy(alpha = 0.8f),
        )
        Spacer(Modifier.weight(1f))
        Box {
            Text(
                current.name,
                fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, fontFamily = StudioFonts.Rounded,
                color = palette.accent, maxLines = 1,
                modifier = Modifier
                    .testTag(InstrumentFilePicker.ROW_TAG)
                    .clickable(role = Role.Button) { open = true }
                    .padding(start = 12.dp, top = 7.dp, bottom = 7.dp),
            )
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                for (section in InstrumentFilePicker.pickerSections(all, mine, current.id)) {
                    Text(
                        section.title,
                        fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = palette.muted,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp).semantics { heading() },
                    )
                    for (item in section.items) {
                        DropdownMenuItem(
                            text = { Text(item.label) },
                            trailingIcon = when {
                                item.checked -> ({ Icon(StudioIcons.Checkmark, null, modifier = Modifier.size(18.dp)) })
                                item.madeWithAI -> ({ Icon(Icons.Filled.AutoAwesome, null, modifier = Modifier.size(18.dp)) })
                                else -> null
                            },
                            onClick = {
                                open = false
                                when (val target = item.target) {
                                    is InstrumentFilePicker.Target.Installed -> engine.playInstrument(target.spec)
                                    is InstrumentFilePicker.Target.Mine ->
                                        engine.playInstrument(target.item.document, target.item.sourceVideoId)
                                }
                            },
                            modifier = Modifier.testTag(item.tag).semantics { selected = item.checked },
                        )
                    }
                }
            }
        }
    }
}
