package com.handstrudel.ui.studio.instruments

import com.handstrudel.engine.StudioMode
import com.handstrudel.instruments.InstrumentDocument
import com.handstrudel.instruments.InstrumentLibrary
import com.handstrudel.instruments.InstrumentTestSupport
import com.handstrudel.instruments.KeptInstrument
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

// Owner: surfaces. The control sheet's "Instrument file" picker: iOS `instrumentFilesVisible`,
// `showsInstrumentFilePicker`, `surfaceOrder`, `surfaceTitle` and `instrumentFilePicker` in
// `iOS/App/ControlSheetView.swift`.
class InstrumentFilePickerTest {
    private val starters = InstrumentTestSupport.starterNames().map { InstrumentTestSupport.library(it) }

    @Test
    fun sectionsFollowTheSurfaceOrderWithTheirTitles() {
        val sections = InstrumentFilePicker.pickerSections(starters, emptyList(), InstrumentLibrary.scaleWheel.id)
        assertEquals(listOf("Wheels", "Radial", "Grids", "Keys", "Strips", "Pads", "Arcs", "Orbs"), sections.map { it.title })
        for (section in sections) {
            val types = section.items.map { (it.target as InstrumentFilePicker.Target.Installed).spec.surfaceType }.toSet()
            assertEquals(1, types.size)
            assertEquals(section.title, InstrumentFilePicker.surfaceTitle(types.single()))
        }
        assertEquals(starters.size, sections.sumOf { it.items.size })
    }

    @Test
    fun onlyGroupsThatHaveInstrumentsAreShown() {
        val few = listOf(InstrumentTestSupport.library("note-grid"), InstrumentLibrary.splitWheel, InstrumentTestSupport.library("halo"))
        val sections = InstrumentFilePicker.pickerSections(few, emptyList(), "none")
        // halo is radial, note-grid a grid: listed in the surface order, not the input order.
        assertEquals(listOf("Wheels", "Radial", "Grids"), sections.map { it.title })
        assertEquals(listOf("Split Wheel", "Halo", "Note Grid"), sections.map { it.items.single().label })
        assertTrue(InstrumentFilePicker.pickerSections(emptyList(), emptyList(), "x").isEmpty())
    }

    @Test
    fun theInstrumentOnStageIsChecked() {
        val sections = InstrumentFilePicker.pickerSections(starters, emptyList(), "builtin.note-grid")
        val items = sections.flatMap { it.items }
        assertEquals(listOf("builtin.note-grid"), items.filter { it.checked }.map { it.id })
        val item = items.single { it.checked }
        assertEquals("instrument-file-builtin.note-grid", item.tag)
        assertFalse(item.madeWithAI)
    }

    @Test
    fun myInstrumentsComeLastWithTheMadeWithAISuffix() {
        val plain = KeptInstrument(InstrumentDocument.fromSpec(InstrumentTestSupport.library("chord-grid").copy(id = "me.chords", name = "My chords")))
        val aiJson = buildJsonObject {
            for ((key, value) in InstrumentTestSupport.libraryJson("halo")) put(key, value)
            put("id", "me.halo")
            put("name", "AI halo")
            put("ai_generated", JsonPrimitive(true))
        }
        val source = UUID.randomUUID()
        val ai = KeptInstrument(InstrumentDocument.fromJson(aiJson), source)
        val sections = InstrumentFilePicker.pickerSections(starters, listOf(plain, ai), "builtin.halo")
        val mine = sections.last()
        assertEquals("My instruments", mine.title)
        assertEquals(listOf("My chords", "AI halo (Made with AI)"), mine.items.map { it.label })
        assertEquals(listOf(false, true), mine.items.map { it.madeWithAI })
        assertEquals(listOf("instrument-file-me.chords", "instrument-file-me.halo"), mine.items.map { it.tag })
        assertEquals(source, (mine.items[1].target as InstrumentFilePicker.Target.Mine).item.sourceVideoId)

        // On stage: the checkmark replaces the suffix and the sparkles.
        val checked = InstrumentFilePicker.pickerSections(starters, listOf(ai), "me.halo").last().items.single()
        assertEquals("AI halo", checked.label)
        assertTrue(checked.checked)
        assertFalse(checked.madeWithAI)

        // No kept instruments: no section.
        assertFalse(InstrumentFilePicker.pickerSections(starters, emptyList(), "x").any { it.title == "My instruments" })
    }

    @Test
    fun visibilityPerBuildKeyModeAndSurface() {
        assertTrue(InstrumentFilePicker.filesVisible(debug = true, surfacesEnabled = false))
        assertTrue(InstrumentFilePicker.filesVisible(debug = false, surfacesEnabled = true))
        assertFalse("release build, remote config never fetched", InstrumentFilePicker.filesVisible(debug = false, surfacesEnabled = false))

        for (mode in StudioMode.entries) {
            val wheel = mode == StudioMode.SPLIT || mode == StudioMode.SCALE
            assertEquals(mode.raw, wheel, InstrumentFilePicker.showsPicker(true, mode, onSurface = false))
            assertTrue(mode.raw, InstrumentFilePicker.showsPicker(true, mode, onSurface = true))
            assertFalse(mode.raw, InstrumentFilePicker.showsPicker(false, mode, onSurface = true))
        }
    }

    @Test
    fun copy() {
        assertEquals("Instrument file", InstrumentFilePicker.ROW_LABEL)
        assertEquals("instrument-file-picker", InstrumentFilePicker.ROW_TAG)
        assertEquals("Plays in your key, scale, chords and sound.", InstrumentFilePicker.SURFACE_LINE)
        assertEquals("unknown", InstrumentFilePicker.surfaceTitle("unknown"))
    }
}
