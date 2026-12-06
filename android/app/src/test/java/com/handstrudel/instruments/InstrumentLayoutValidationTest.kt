package com.handstrudel.instruments

import com.handstrudel.instruments.InstrumentLayout.Behavior
import com.handstrudel.instruments.InstrumentLayout.Expression
import com.handstrudel.instruments.InstrumentLayout.Frame
import com.handstrudel.instruments.InstrumentLayout.GestureExpression
import com.handstrudel.instruments.InstrumentLayout.GestureHand
import com.handstrudel.instruments.InstrumentLayout.GestureInput
import com.handstrudel.instruments.InstrumentLayout.Gestures
import com.handstrudel.instruments.InstrumentLayout.Hand
import com.handstrudel.instruments.InstrumentLayout.Motion
import com.handstrudel.instruments.InstrumentLayout.Orientation
import com.handstrudel.instruments.InstrumentLayout.PadShape
import com.handstrudel.instruments.InstrumentLayout.Play
import com.handstrudel.instruments.InstrumentLayout.Role
import com.handstrudel.instruments.InstrumentLayout.Surface
import com.handstrudel.instruments.InstrumentLayout.SurfaceType
import com.handstrudel.instruments.InstrumentLayout.Zone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * iOS `InstrumentLayoutTests`, "Playability rules": what the loader repairs and refuses in a
 * format 2 instrument (`shared/instruments/README.md`), on layouts built in code. The shared
 * fixtures cover the same rules from files (`InstrumentFixturesTest`).
 */
class InstrumentLayoutValidationTest {
    private fun load(surface: Surface, zones: List<Zone>, gestures: Gestures = Gestures()): InstrumentSpec.Loaded =
        InstrumentSpec(
            format = InstrumentSpec.FORMAT_NAME, formatVersion = 2, id = "community.test", name = "Test", description = null,
            surface = InstrumentSpec.SplitWheel.UNUSED, chords = InstrumentSpec.Chords(InstrumentSpec.Side.LEFT),
            notes = InstrumentSpec.Notes(InstrumentSpec.NoteSource.SCALE_ONE_OCTAVE, octaveBand = false, highlightChordTones = null),
            layout = InstrumentLayout(surface, zones, gestures),
        ).validated()

    private val note = Zone(Role.NOTE, degree = 0)
    private fun InstrumentSpec.Loaded.zones(): List<Zone> = spec!!.layout!!.zones

    // ---- Ports of the iOS tests ----

    @Test fun minimumZoneSizeIsEnforcedOnEverySurface() {
        // Keys: 7 across, 10 up.
        assertEquals(7, load(Surface(SurfaceType.KEYS), List(8) { note }).zones().size)
        assertEquals(10, load(Surface(SurfaceType.KEYS, orientation = Orientation.VERTICAL), List(13) { note }).zones().size)
        // Radial and arc capacity follows the ring.
        val radial = load(Surface(SurfaceType.RADIAL, innerRadius = 0.2, outerRadius = 0.6), List(16) { note })
        assertEquals(listOf(InstrumentIssue.ZONES_DROPPED), radial.issues)
        val ring = radial.spec!!.layout!!
        val geometry = InstrumentSurfaceGeometry.reference(ring)
        assertEquals(9, ring.zones.size)
        for (index in ring.zones.indices) assertTrue(geometry.shape(index).minimumSide >= 44)
        // Pads grow.
        val tiny = Zone(Role.NOTE, degree = 0, frame = Frame(0.4, 0.4, 0.01, 0.01))
        val grown = load(Surface(SurfaceType.PADS), listOf(tiny))
        assertEquals(listOf(InstrumentIssue.ZONE_RESIZED), grown.issues)
        val pad = InstrumentSurfaceGeometry.reference(grown.spec!!.layout!!).shape(0)
        assertTrue(pad.minimumSide >= 44 - 0.01)
    }

    @Test fun zoneCountPerHand() {
        assertEquals(16, load(Surface(SurfaceType.GRID, rows = 4, columns = 5), List(20) { note }).zones().size)
        val left = note.copy(hand = Hand.LEFT)
        val right = note.copy(hand = Hand.RIGHT)
        val split = load(Surface(SurfaceType.GRID, rows = 6, columns = 6), List(17) { left } + List(3) { right })
        assertEquals(listOf(InstrumentIssue.ZONES_DROPPED), split.issues)
        assertEquals(16, split.zones().count { it.hand == Hand.LEFT })
        assertEquals(3, split.zones().count { it.hand == Hand.RIGHT })
    }

    @Test fun overlappingZonesAreRejected() {
        fun pad(x: Double, y: Double) = Zone(Role.NOTE, degree = 0, frame = Frame(x, y, 0.3, 0.2), shape = PadShape.ROUNDED)
        val overlapping = load(Surface(SurfaceType.PADS), listOf(pad(0.1, 0.1), pad(0.35, 0.2)))
        assertEquals(listOf(InstrumentIssue.ZONES_OVERLAP), overlapping.issues)
        assertNull(overlapping.spec)
        assertEquals("touching edges are fine", emptyList<InstrumentIssue>(), load(Surface(SurfaceType.PADS), listOf(pad(0.1, 0.1), pad(0.4, 0.1))).issues)
        // Orbs apart at rest overlap once their drift is counted.
        val apart = listOf(pad(0.1, 0.1), pad(0.42, 0.1))
        assertEquals(emptyList<InstrumentIssue>(), load(Surface(SurfaceType.ORBS, motion = Motion.DRIFT, amount = 0.0, period = 8.0), apart).issues)
        assertEquals(
            listOf(InstrumentIssue.ZONES_OVERLAP),
            load(Surface(SurfaceType.ORBS, motion = Motion.DRIFT, amount = 0.05, period = 8.0), apart).issues,
        )
    }

    @Test fun oneExpressionPerGesture() {
        val result = load(
            Surface(SurfaceType.KEYS), listOf(note),
            Gestures(
                play = Play.PINCH,
                expressions = listOf(
                    GestureExpression(GestureHand.RIGHT, GestureInput.ROTATION, Expression.FILTER),
                    GestureExpression(GestureHand.RIGHT, GestureInput.ROTATION, Expression.REVERB), // same gesture
                    GestureExpression(GestureHand.LEFT, GestureInput.PINCH, Expression.DELAY), // the play gesture
                    GestureExpression(GestureHand.LEFT, GestureInput.Y, Expression.FILTER), // filter already driven
                    GestureExpression(GestureHand.LEFT, GestureInput.Y, Expression.REVERB),
                ),
            ),
        )
        assertEquals(listOf(InstrumentIssue.GESTURE_DROPPED), result.issues)
        assertEquals(listOf(Expression.FILTER, Expression.REVERB), result.spec!!.layout!!.gestures.expressions.map { it.parameter })
        // With hover play, pinch is free to shape the sound.
        val hover = load(
            Surface(SurfaceType.KEYS), listOf(note),
            Gestures(play = Play.HOVER, expressions = listOf(GestureExpression(GestureHand.LEFT, GestureInput.PINCH, Expression.DELAY))),
        )
        assertEquals(emptyList<InstrumentIssue>(), hover.issues)
    }

    @Test fun v1FilesStillLoadAndWheelsKeepTheirFields() {
        val wheel = InstrumentTestSupport.library("scale-wheel")
        assertEquals(1, wheel.formatVersion)
        assertNull(wheel.layout)
        assertFalse(wheel.isSurfaceInstrument)
        val encoded = wheel.toJson()
        assertNull("wheels encode exactly as format 1", encoded["zones"])
        assertNotNull(encoded["chords"])
        val grid = InstrumentTestSupport.library("note-grid")
        val gridObject = grid.toJson()
        assertNull("surfaces encode without wheel fields", gridObject["chords"])
        assertNull(gridObject["notes"])
        assertEquals(grid, InstrumentTestSupport.load(gridObject).spec)
    }

    // ---- The rules one by one ----

    @Test fun aLayoutNeedsCompleteZones() {
        assertEquals(listOf(InstrumentIssue.ZONES_MISSING), load(Surface(SurfaceType.GRID), emptyList()).issues)
        // Each role needs its own field.
        val incomplete = listOf(
            Zone(Role.NOTE), Zone(Role.CHORD), Zone(Role.CHORD_TONE), Zone(Role.DRUM), Zone(Role.EXPRESSION),
            Zone(Role.NOTE, slot = 1), Zone(Role.CHORD, degree = 1),
        )
        for (zone in incomplete) {
            val result = load(Surface(SurfaceType.GRID), listOf(note, zone))
            assertEquals("$zone", listOf(InstrumentIssue.ZONE_INVALID), result.issues)
            assertNull(result.spec)
        }
        // Pads and orbs need a frame.
        assertEquals(listOf(InstrumentIssue.ZONE_INVALID), load(Surface(SurfaceType.PADS), listOf(note)).issues)
        assertEquals(listOf(InstrumentIssue.ZONE_INVALID), load(Surface(SurfaceType.ORBS), listOf(note)).issues)
        // A rejection is the first failing rule, whatever else is wrong.
        val wrongEverywhere = load(Surface(SurfaceType.GRID, rows = 99), listOf(Zone(Role.NOTE, degree = 99), Zone(Role.DRUM)))
        assertEquals(listOf(InstrumentIssue.ZONE_INVALID), wrongEverywhere.issues)
    }

    @Test fun surfaceValuesAreClampedAndDefaultsAreFilledWithoutAnIssue() {
        // A missing value takes its default and is not a repair.
        val defaults = load(Surface(SurfaceType.GRID), listOf(note))
        assertEquals(emptyList<InstrumentIssue>(), defaults.issues)
        assertEquals(Surface(SurfaceType.GRID, rows = 3, columns = 4), defaults.spec!!.layout!!.surface)

        val grid = load(Surface(SurfaceType.GRID, rows = 0, columns = 9), listOf(note))
        assertEquals(listOf(InstrumentIssue.SURFACE_CLAMPED), grid.issues)
        assertEquals(Surface(SurfaceType.GRID, rows = 1, columns = 6), grid.spec!!.layout!!.surface)

        // Keys and strips only keep an orientation; fields other surfaces use are cleared silently.
        val keys = load(Surface(SurfaceType.KEYS, rows = 5, innerRadius = 0.9, amount = 3.0), listOf(note))
        assertEquals(emptyList<InstrumentIssue>(), keys.issues)
        assertEquals(Surface(SurfaceType.KEYS, orientation = Orientation.HORIZONTAL), keys.spec!!.layout!!.surface)

        val radial = load(Surface(SurfaceType.RADIAL), listOf(note))
        assertEquals(Surface(SurfaceType.RADIAL, innerRadius = 0.35, outerRadius = 1.0), radial.spec!!.layout!!.surface)
        // The ring stays at least 0.3 deep: the hole gives way, not the rim.
        val shallow = load(Surface(SurfaceType.RADIAL, innerRadius = 0.6, outerRadius = 0.7), listOf(note))
        assertEquals(listOf(InstrumentIssue.SURFACE_CLAMPED), shallow.issues)
        assertEquals(Surface(SurfaceType.RADIAL, innerRadius = 0.4, outerRadius = 0.7), shallow.spec!!.layout!!.surface)
        // A default that no longer fits under a small rim follows it, without an issue.
        val small = load(Surface(SurfaceType.RADIAL, outerRadius = 0.6), listOf(note))
        assertEquals(emptyList<InstrumentIssue>(), small.issues)
        assertEquals(Surface(SurfaceType.RADIAL, innerRadius = 0.3, outerRadius = 0.6), small.spec!!.layout!!.surface)

        val arc = load(Surface(SurfaceType.ARC), listOf(note))
        assertEquals(emptyList<InstrumentIssue>(), arc.issues)
        assertEquals(
            Surface(SurfaceType.ARC, innerRadius = 0.45, outerRadius = 1.0, startAngle = -70.0, endAngle = 70.0),
            arc.spec!!.layout!!.surface,
        )
        // An arc is at least 60° wide and stays inside ±100°.
        val narrow = load(Surface(SurfaceType.ARC, startAngle = 80.0, endAngle = 90.0), listOf(note))
        assertEquals(listOf(InstrumentIssue.SURFACE_CLAMPED), narrow.issues)
        assertEquals(40.0, narrow.spec!!.layout!!.surface.startAngle!!, 0.0)
        assertEquals(100.0, narrow.spec!!.layout!!.surface.endAngle!!, 0.0)

        val orbs = load(Surface(SurfaceType.ORBS), listOf(note.copy(frame = Frame(0.1, 0.1, 0.3, 0.3))))
        assertEquals(emptyList<InstrumentIssue>(), orbs.issues)
        assertEquals(Surface(SurfaceType.ORBS, motion = Motion.DRIFT, amount = 0.02, period = 8.0), orbs.spec!!.layout!!.surface)
        val wild = load(Surface(SurfaceType.ORBS, motion = Motion.PULSE, amount = 0.5, period = 0.1), listOf(note.copy(frame = Frame(0.1, 0.1, 0.3, 0.3))))
        assertEquals(listOf(InstrumentIssue.SURFACE_CLAMPED), wild.issues)
        assertEquals(Surface(SurfaceType.ORBS, motion = Motion.PULSE, amount = 0.06, period = 2.0), wild.spec!!.layout!!.surface)

        assertEquals(Surface(SurfaceType.PADS), load(Surface(SurfaceType.PADS, rows = 3), listOf(note.copy(frame = Frame(0.1, 0.1, 0.3, 0.3)))).spec!!.layout!!.surface)
    }

    @Test fun roleValuesAreClampedAndOtherRolesFieldsAreCleared() {
        val result = load(
            Surface(SurfaceType.GRID),
            listOf(
                Zone(Role.NOTE, degree = 30, octave = 5),
                Zone(Role.CHORD, slot = -1, octave = -9),
                Zone(Role.CHORD_TONE, tone = 4),
                // Fields of other roles, and values that only repeat the default, are dropped silently.
                Zone(
                    Role.DRUM, drum = InstrumentLayout.Drum.KICK, degree = 3, octave = 1, behavior = Behavior.LATCH,
                    octaveBands = true, hand = Hand.ANY, frame = Frame(0.0, 0.0, 0.5, 0.5), shape = PadShape.ROUND,
                ),
                Zone(Role.NOTE, degree = 2, octave = 0, behavior = Behavior.HOLD, hand = Hand.LEFT),
                Zone(Role.EXPRESSION, parameter = Expression.FILTER, axis = InstrumentLayout.Axis.Y, octave = 2),
            ),
        )
        assertEquals(listOf(InstrumentIssue.ZONE_CLAMPED), result.issues)
        assertEquals(
            listOf(
                Zone(Role.NOTE, degree = 20, octave = 2),
                Zone(Role.CHORD, slot = 0, octave = -2),
                Zone(Role.CHORD_TONE, tone = 3),
                Zone(Role.DRUM, drum = InstrumentLayout.Drum.KICK),
                Zone(Role.NOTE, degree = 2, hand = Hand.LEFT),
                Zone(Role.EXPRESSION, parameter = Expression.FILTER, axis = InstrumentLayout.Axis.Y),
            ),
            result.zones(),
        )
    }

    @Test fun labelsAreTrimmedToTwelveCharacters() {
        val result = load(
            Surface(SurfaceType.GRID),
            listOf(
                note.copy(label = "  Boom  "),
                note.copy(label = "A very long label"),
                note.copy(label = "   "),
                note.copy(label = "Kick"),
            ),
        )
        assertEquals(listOf(InstrumentIssue.LABEL_TRIMMED), result.issues)
        assertEquals(listOf("Boom", "A very long", null, "Kick"), result.zones().map { it.label })
    }

    @Test fun freeZonesAreMovedInsideAndGrownAroundTheirCentre() {
        // Hanging off the right edge: moved back in, same size.
        val moved = load(Surface(SurfaceType.PADS), listOf(note.copy(frame = Frame(0.9, -0.2, 0.3, 0.3))))
        assertEquals(listOf(InstrumentIssue.ZONE_MOVED), moved.issues)
        assertEquals(Frame(0.7, 0.0, 0.3, 0.3), moved.zones().single().frame)

        // Bigger than the play area: cut to it.
        val huge = load(Surface(SurfaceType.PADS), listOf(note.copy(frame = Frame(0.0, 0.0, 1.5, 0.5))))
        assertEquals(listOf(InstrumentIssue.ZONE_MOVED), huge.issues)
        assertEquals(Frame(0.0, 0.0, 1.0, 0.5), huge.zones().single().frame)

        // Too small: grown around its centre to 44 points on the 340 × 480 reference area.
        val grown = load(Surface(SurfaceType.PADS), listOf(note.copy(frame = Frame(0.5, 0.5, 0.05, 0.05))))
        assertEquals(listOf(InstrumentIssue.ZONE_RESIZED), grown.issues)
        val frame = grown.zones().single().frame!!
        assertEquals(0.129412, frame.w, 0.0) // 44 / 340, rounded up at six decimals
        assertEquals(0.091667, frame.h, 0.0) // 44 / 480
        assertEquals(0.460294, frame.x, 0.0)
        assertEquals(0.479167, frame.y, 0.0)
        assertTrue(frame.w * 340 >= 44 && frame.h * 480 >= 44)
        // The repaired frame is stable: it reloads with nothing to repair.
        assertEquals(emptyList<InstrumentIssue>(), load(Surface(SurfaceType.PADS), listOf(note.copy(frame = frame))).issues)

        // Only one side too small: only that side grows.
        val thin = load(Surface(SurfaceType.PADS), listOf(note.copy(frame = Frame(0.2, 0.2, 0.4, 0.01))))
        assertEquals(listOf(InstrumentIssue.ZONE_RESIZED), thin.issues)
        assertEquals(0.4, thin.zones().single().frame!!.w, 0.0)
        assertEquals(0.091667, thin.zones().single().frame!!.h, 0.0)

        // A tiny pad in a corner grows and is then moved back inside; both are reported, in rule order.
        val corner = load(Surface(SurfaceType.PADS), listOf(note.copy(frame = Frame(1.2, 0.99, 0.01, 0.01))))
        assertEquals(listOf(InstrumentIssue.ZONE_MOVED, InstrumentIssue.ZONE_RESIZED), corner.issues)
        val cornered = corner.zones().single().frame!!
        assertEquals(1.0, cornered.x + cornered.w, 1e-9)
        assertEquals(1.0, cornered.y + cornered.h, 1e-9)
    }

    @Test fun octaveBandsNeedEightyEightPoints() {
        // 7 keys across the 480-point reference height: tall enough.
        val keys = load(Surface(SurfaceType.KEYS), List(7) { note.copy(octaveBands = true) })
        assertEquals(emptyList<InstrumentIssue>(), keys.issues)
        assertTrue(keys.zones().all { it.hasOctaveBands })
        // 6 strips up the reference height are 80 points each: bands removed.
        val strips = load(Surface(SurfaceType.STRIPS, orientation = Orientation.VERTICAL), List(6) { note.copy(octaveBands = true) })
        assertEquals(listOf(InstrumentIssue.OCTAVE_BANDS_REMOVED), strips.issues)
        assertTrue(strips.zones().none { it.hasOctaveBands })
        assertTrue(strips.zones().all { it.octaveBands == null })
        // 5 strips are 96 points each.
        assertEquals(emptyList<InstrumentIssue>(), load(Surface(SurfaceType.STRIPS, orientation = Orientation.VERTICAL), List(5) { note.copy(octaveBands = true) }).issues)
        // A ring bands by its depth: 0.5 of 170 = 85 points is too shallow, 0.52 = 88.4 is enough.
        assertEquals(
            listOf(InstrumentIssue.OCTAVE_BANDS_REMOVED),
            load(Surface(SurfaceType.RADIAL, innerRadius = 0.5, outerRadius = 1.0), List(4) { note.copy(octaveBands = true) }).issues,
        )
        assertEquals(
            emptyList<InstrumentIssue>(),
            load(Surface(SurfaceType.RADIAL, innerRadius = 0.48, outerRadius = 1.0), List(4) { note.copy(octaveBands = true) }).issues,
        )
        // `octave_bands: false` is just dropped, with no issue.
        val off = load(Surface(SurfaceType.KEYS), listOf(note.copy(octaveBands = false)))
        assertEquals(emptyList<InstrumentIssue>(), off.issues)
        assertNull(off.zones().single().octaveBands)
        // Drums and expression zones never band; normalising already dropped the flag silently.
        val drum = load(Surface(SurfaceType.KEYS), listOf(Zone(Role.DRUM, drum = InstrumentLayout.Drum.SNARE, octaveBands = true)))
        assertEquals(emptyList<InstrumentIssue>(), drum.issues)
        assertFalse(drum.zones().single().hasOctaveBands)
    }

    @Test fun aZoneParameterBlocksTheSameParameterOnAGestureAndSixIsTheLimit() {
        val filterStrip = Zone(Role.EXPRESSION, parameter = Expression.FILTER)
        val blocked = load(
            Surface(SurfaceType.KEYS), listOf(note, filterStrip),
            Gestures(expressions = listOf(GestureExpression(GestureHand.LEFT, GestureInput.X, Expression.FILTER))),
        )
        assertEquals(listOf(InstrumentIssue.GESTURE_DROPPED), blocked.issues)
        assertTrue(blocked.spec!!.layout!!.gestures.expressions.isEmpty())

        // Seven different gestures on seven different parameters: the seventh is dropped.
        val inputs = listOf(
            GestureInput.X, GestureInput.Y, GestureInput.SPREAD, GestureInput.FIST, GestureInput.ROTATION,
            GestureInput.THUMB_CURL, GestureInput.INDEX_CURL,
        )
        val parameters = listOf(
            Expression.FILTER, Expression.HIPASS, Expression.REVERB, Expression.DELAY, Expression.VOLUME,
            Expression.PAN, Expression.DRIVE,
        )
        val many = load(
            Surface(SurfaceType.KEYS), listOf(note),
            Gestures(expressions = inputs.indices.map { GestureExpression(GestureHand.RIGHT, inputs[it], parameters[it]) }),
        )
        assertEquals(listOf(InstrumentIssue.GESTURE_DROPPED), many.issues)
        assertEquals(parameters.take(6), many.spec!!.layout!!.gestures.expressions.map { it.parameter })
        assertEquals(6, Gestures.EXPRESSION_LIMIT)

        // The same input on the other hand is a different gesture.
        val bothHands = load(
            Surface(SurfaceType.KEYS), listOf(note),
            Gestures(
                expressions = listOf(
                    GestureExpression(GestureHand.LEFT, GestureInput.X, Expression.FILTER),
                    GestureExpression(GestureHand.RIGHT, GestureInput.X, Expression.PAN, invert = true),
                ),
            ),
        )
        assertEquals(emptyList<InstrumentIssue>(), bothHands.issues)
        assertEquals(2, bothHands.spec!!.layout!!.gestures.expressions.size)
    }

    @Test fun repairsAreReportedOnceEachInRuleOrder() {
        val result = load(
            Surface(SurfaceType.ORBS, amount = 0.5),
            listOf(
                Zone(Role.NOTE, degree = 99, label = "A very long label", octaveBands = true, frame = Frame(-0.5, 0.0, 0.02, 0.02)),
                Zone(Role.NOTE, degree = 98, label = "Another long label", octaveBands = true, frame = Frame(0.6, 1.4, 0.02, 0.02)),
            ),
            Gestures(
                expressions = listOf(
                    GestureExpression(GestureHand.LEFT, GestureInput.PINCH, Expression.PAN),
                    GestureExpression(GestureHand.RIGHT, GestureInput.PINCH, Expression.CRUSH),
                ),
            ),
        )
        assertEquals(
            listOf(
                InstrumentIssue.SURFACE_CLAMPED, InstrumentIssue.ZONE_CLAMPED, InstrumentIssue.LABEL_TRIMMED,
                InstrumentIssue.ZONE_MOVED, InstrumentIssue.ZONE_RESIZED, InstrumentIssue.OCTAVE_BANDS_REMOVED,
                InstrumentIssue.GESTURE_DROPPED,
            ),
            result.issues,
        )
        // What comes out needs no more repairs.
        val again = result.spec!!.validated()
        assertEquals(emptyList<InstrumentIssue>(), again.issues)
        assertEquals(result.spec, again.spec)
    }

    @Test fun nameAndDescriptionRepairsComeBeforeTheLayouts() {
        val spec = InstrumentSpec(
            format = InstrumentSpec.FORMAT_NAME, formatVersion = 2, id = "community.test", name = "  Pads  ", description = "  ",
            surface = InstrumentSpec.SplitWheel.UNUSED, chords = InstrumentSpec.Chords(InstrumentSpec.Side.LEFT),
            notes = InstrumentSpec.Notes(InstrumentSpec.NoteSource.SCALE_ONE_OCTAVE, octaveBand = false),
            layout = InstrumentLayout(Surface(SurfaceType.GRID, rows = 20), listOf(note)),
        )
        val result = spec.validated()
        assertEquals(
            listOf(InstrumentIssue.NAME_TRIMMED, InstrumentIssue.DESCRIPTION_TRIMMED, InstrumentIssue.SURFACE_CLAMPED),
            result.issues,
        )
        assertEquals("Pads", result.spec!!.name)
        assertNull(result.spec!!.description)
        // A rejected layout rejects the instrument with that one issue.
        val rejected = spec.copy(layout = InstrumentLayout(Surface(SurfaceType.GRID), emptyList())).validated()
        assertEquals(listOf(InstrumentIssue.ZONES_MISSING), rejected.issues)
        assertNull(rejected.spec)
    }
}
