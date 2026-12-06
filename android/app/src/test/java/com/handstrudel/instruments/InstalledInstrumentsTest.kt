package com.handstrudel.instruments

import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.UUID

/**
 * [InstalledInstruments] (docs/android-1.0.3-parity.md 3.2; iOS `InstrumentCatalog.shared.all`
 * and `merge`): one list per writer, and `all` is the bundled instruments followed by the
 * catalogue's that do not reuse a bundled id.
 *
 * Created by the 1.0.3 seams commit; owner: format.
 */
class InstalledInstrumentsTest {
    @Before @After fun restore() {
        InstalledInstruments.setCatalog(emptyList())
        InstalledInstruments.setMine(emptyList())
        InstrumentLibrary.resetForTests()
    }

    private fun wheel(id: String, name: String = "Wheel") = InstrumentLibrary.scaleWheel.copy(id = id, name = name)

    @Test fun withNothingInstalledEverythingIsTheBundledLibrary() {
        assertTrue(InstalledInstruments.catalog.value.isEmpty())
        assertTrue(InstalledInstruments.mine.value.isEmpty())
        assertEquals(InstrumentLibrary.all, InstalledInstruments.bundled)
        assertEquals(InstrumentLibrary.all, InstalledInstruments.all.value)
    }

    @Test fun theCatalogueFollowsTheBundledInstruments() {
        val first = wheel("community.first", "First")
        val second = wheel("community.second", "Second")
        InstalledInstruments.setCatalog(listOf(second, first))

        assertEquals(listOf(second, first), InstalledInstruments.catalog.value)
        // The catalogue keeps the order remote accepted it in; `merge` does not sort.
        assertEquals(InstrumentLibrary.all + listOf(second, first), InstalledInstruments.all.value)

        InstalledInstruments.setCatalog(emptyList())
        assertEquals(InstrumentLibrary.all, InstalledInstruments.all.value)
    }

    @Test fun aBundledFileWinsOverACatalogueEntryWithItsId() {
        val impostor = wheel(InstrumentLibrary.SCALE_WHEEL_ID, "Not the scale wheel")
        val other = wheel("community.other")
        InstalledInstruments.setCatalog(listOf(impostor, other))

        // The catalogue list is what remote published; `all` leaves the collision out.
        assertEquals(listOf(impostor, other), InstalledInstruments.catalog.value)
        assertEquals(InstrumentLibrary.all + other, InstalledInstruments.all.value)
        assertSame(InstrumentLibrary.scaleWheel, InstalledInstruments.all.value.first { it.id == InstrumentLibrary.SCALE_WHEEL_ID })

        assertEquals(listOf(other), InstalledInstruments.merge(emptyList(), listOf(other)))
        assertEquals(listOf(impostor), InstalledInstruments.merge(listOf(impostor), listOf(impostor)))
    }

    @Test fun allFollowsTheLibraryWhenItIsInstalledLater() {
        val catalogue = wheel("community.other")
        InstalledInstruments.setCatalog(listOf(catalogue))
        val extra = wheel("builtin.extra", "Extra")

        InstrumentLibrary.installFrom(
            listOf(InstrumentLibrary.scaleWheel, InstrumentLibrary.splitWheel, extra).map { it.toJson().toString().toByteArray() },
        )
        assertEquals(listOf("builtin.extra", "builtin.scale-wheel", "builtin.split-wheel", "community.other"),
            InstalledInstruments.all.value.map { it.id })
        assertEquals(InstalledInstruments.bundled + catalogue, InstalledInstruments.all.value)
    }

    @Test fun myInstrumentsAreTheirOwnList() {
        val document = InstrumentDocument.fromSpec(wheel("gen.orbit", "Orbit")).edited { it["ai_generated"] = JsonPrimitive(true) }
        val source = UUID.fromString("3f2b8c1e-4a5d-4e6f-9a0b-1c2d3e4f5a6b")
        val kept = KeptInstrument(document, source)
        InstalledInstruments.setMine(listOf(kept))

        assertEquals(listOf(kept), InstalledInstruments.mine.value)
        assertEquals("Orbit", kept.name)
        assertTrue(kept.isAIGenerated)
        assertFalse(KeptInstrument(InstrumentDocument.fromSpec(wheel("gen.plain"))).isAIGenerated)
        // My instruments are listed by the picker under their own heading, not in `all`.
        assertEquals(InstrumentLibrary.all, InstalledInstruments.all.value)
    }
}
