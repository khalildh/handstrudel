package com.handstrudel.social.instruments

import com.handstrudel.capture.upload.InstrumentSharingOptions
import com.handstrudel.instruments.PostedInstrument
import com.handstrudel.social.model.PostInstrumentSummary
import com.handstrudel.ui.social.instruments.MyInstrumentsText
import com.handstrudel.ui.social.instruments.PostInstrumentChipText
import com.handstrudel.ui.social.instruments.StageInstrumentChipText
import org.junit.Assert.assertEquals
import org.junit.Test

/** The chip, stage chip, composer and My instruments texts (iOS `Social/InstrumentViews.swift`, `PostComposerView`). */
class SharingTextsTest {
    @Test fun theChipSpeaksTheNameAndTheCredit() {
        val ai = PostInstrumentSummary("Orbit", PostInstrumentSummary.Kind.OWN, aiGenerated = true)
        assertEquals("Instrument: Orbit, made with AI", PostInstrumentChipText.label(ai))
        assertEquals("Instrument by @cyd", PostInstrumentChipText.value(ai, "cyd"))
        val copy = PostInstrumentSummary("Orbit", PostInstrumentSummary.Kind.COPY)
        assertEquals("Instrument: Orbit", PostInstrumentChipText.label(copy))
        assertEquals("", PostInstrumentChipText.value(copy, "cyd"))
    }

    @Test fun theStageChipSpeaksTheInstrumentAndTheSound() {
        assertEquals("Instrument: Wide Wheel", StageInstrumentChipText.label("Wide Wheel"))
        assertEquals("Sound: Grand Piano", StageInstrumentChipText.value("Grand Piano"))
    }

    @Test fun myInstrumentsTexts() {
        assertEquals("My instruments", MyInstrumentsText.TITLE)
        assertEquals("No instruments yet", MyInstrumentsText.EMPTY_TITLE)
        assertEquals("Save an instrument from a post, remix one, or import a .handstrudel-instrument file.", MyInstrumentsText.EMPTY_DETAIL)
        assertEquals("On this device only", MyInstrumentsText.DEVICE_ONLY)
        assertEquals("Delete this instrument?", MyInstrumentsText.DELETE_TITLE)
        assertEquals("Delete Orbit", MyInstrumentsText.deleteButton("Orbit"))
        assertEquals("Play Orbit", MyInstrumentsText.play("Orbit"))
        assertEquals("More for Orbit", MyInstrumentsText.more("Orbit"))
        assertEquals("Android-only: iOS shows the system's error.", "Couldn't export this instrument.", MyInstrumentsText.EXPORT_FAILED)
        assertEquals(listOf("application/json", "application/octet-stream", "*/*"), MyInstrumentsText.IMPORT_TYPES.drop(1))
    }

    @Test fun theComposerLabels() {
        val played = PostedInstrument(InstrumentSamples.generated())
        assertEquals("Share instrument: Orbit", InstrumentSharingOptions.shareLabel(played))
        assertEquals("Allow remixes", InstrumentSharingOptions.ALLOW_REMIXES_LABEL)
    }
}
