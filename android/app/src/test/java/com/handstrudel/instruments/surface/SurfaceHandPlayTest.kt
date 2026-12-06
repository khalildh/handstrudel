package com.handstrudel.instruments.surface

import com.handstrudel.engine.HandData
import com.handstrudel.engine.HandsState
import com.handstrudel.instruments.InstrumentLayout
import com.handstrudel.instruments.InstrumentLayout.Expression
import com.handstrudel.instruments.InstrumentLayout.GestureExpression
import com.handstrudel.instruments.InstrumentLayout.GestureHand
import com.handstrudel.instruments.InstrumentLayout.GestureInput
import com.handstrudel.instruments.InstrumentLayout.Hand
import com.handstrudel.instruments.InstrumentLayout.Play
import com.handstrudel.instruments.InstrumentTestSupport
import com.handstrudel.instruments.surface.SurfaceHandPlay.Call
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// Owner: surfaces. Hand play: iOS `InstrumentSurfaceModeController.tick` and `screenPoint`
// (`iOS/Engine/InstrumentSurfacePlayer.swift` 418-477), through `SurfaceHandPlay`.
class SurfaceHandPlayTest {
    private val pinchLayout = InstrumentTestSupport.library("scale-keys").layout!!

    private fun hand(pinch: Double, x: Double = 0.5, y: Double = 0.5, spread: Double = 0.3, fist: Double = 0.0) =
        HandData(emptyList(), "Left", y = 0.2, x = 0.7, spread = spread, pinch = pinch, pinchX = x, pinchY = y, fist = fist, fingersUp = 5)

    // A square stage and a square camera: camera points map straight onto the stage.
    private fun SurfaceHandPlay.step(layout: InstrumentLayout, hands: HandsState, active: Set<String> = emptySet()) =
        frame(layout, hands, 100.0, 100.0, 1.0) { it in active }

    @Test
    fun pinchPhasesBeginMoveAndEnd() {
        val play = SurfaceHandPlay()
        val layout = pinchLayout.copy(gestures = InstrumentLayout.Gestures(Play.PINCH))
        // Like iOS, the untracked left hand ends its contact on every frame (a no-op on the player).
        val noLeft = Call.End("hand-left")
        assertEquals(listOf<Call>(noLeft), play.step(layout, HandsState(right = hand(0.3))).calls)
        assertEquals(
            listOf(noLeft, Call.Begin("hand-right", 50.0, 50.0, Hand.RIGHT)),
            play.step(layout, HandsState(right = hand(0.9))).calls,
        )
        assertEquals(
            listOf(noLeft, Call.Move("hand-right", 20.0, 30.0)),
            play.step(layout, HandsState(right = hand(0.85, x = 0.2, y = 0.3))).calls,
        )
        // Between the thresholds: still held, no call.
        assertEquals(listOf<Call>(noLeft), play.step(layout, HandsState(right = hand(0.6))).calls)
        assertEquals(listOf(noLeft, Call.End("hand-right")), play.step(layout, HandsState(right = hand(0.4))).calls)
    }

    @Test
    fun aLostHandEndsItsContactAndReleasesItsPinch() {
        val play = SurfaceHandPlay()
        val layout = pinchLayout.copy(gestures = InstrumentLayout.Gestures(Play.PINCH))
        play.step(layout, HandsState(left = hand(0.9)))
        val frame = play.step(layout, HandsState())
        assertEquals(listOf<Call>(Call.End("hand-left"), Call.End("hand-right")), frame.calls)
        assertEquals(emptyList<Pair<Float, Float>>(), frame.cursors)
        // The pinch was released with the hand: pinching again begins anew.
        assertEquals(
            listOf<Call>(Call.Begin("hand-left", 50.0, 50.0, Hand.LEFT), Call.End("hand-right")),
            play.step(layout, HandsState(left = hand(0.9))).calls,
        )
    }

    @Test
    fun hoverBeginsThenMovesEveryFrame() {
        val play = SurfaceHandPlay()
        val layout = pinchLayout.copy(gestures = InstrumentLayout.Gestures(Play.HOVER))
        assertEquals(
            listOf<Call>(Call.Begin("hand-left", 50.0, 50.0, Hand.LEFT), Call.End("hand-right")),
            play.step(layout, HandsState(left = hand(0.0))).calls,
        )
        assertEquals(
            listOf<Call>(Call.End("hand-left"), Call.Move("hand-right", 10.0, 90.0)),
            play.step(layout, HandsState(right = hand(0.0, x = 0.1, y = 0.9)), active = setOf("hand-right")).calls,
        )
    }

    @Test
    fun gestureExpressionsFollowTheirHandAndInvert() {
        val play = SurfaceHandPlay()
        val layout = pinchLayout.copy(
            gestures = InstrumentLayout.Gestures(
                Play.PINCH,
                listOf(
                    GestureExpression(GestureHand.LEFT, GestureInput.SPREAD, Expression.REVERB),
                    GestureExpression(GestureHand.RIGHT, GestureInput.FIST, Expression.FILTER, invert = true),
                    GestureExpression(GestureHand.RIGHT, GestureInput.Y, Expression.DELAY),
                ),
            ),
        )
        val calls = play.step(layout, HandsState(left = hand(0.0, spread = 0.25), right = hand(0.0, fist = 1.4))).calls
        assertEquals(
            listOf<Call>(
                Call.Expression(Expression.REVERB, 0.25),
                Call.Expression(Expression.FILTER, 0.0), // fist clamps to 1, inverted
                Call.Expression(Expression.DELAY, 0.2),
            ),
            calls,
        )
        // No hand, no expression.
        assertEquals(listOf<Call>(Call.End("hand-left"), Call.End("hand-right")), play.step(layout, HandsState()).calls)
    }

    @Test
    fun cursorsAreTheTrackedHandsPinchPointsLeftFirst() {
        val play = SurfaceHandPlay()
        val frame = play.step(pinchLayout, HandsState(left = hand(0.0, x = 0.1, y = 0.2), right = hand(0.0, x = 0.9, y = 0.8)))
        assertEquals(listOf(10f to 20f, 90f to 80f), frame.cursors)
    }

    @Test
    fun screenPointAspectFillsTheCamera() {
        // Portrait 9:19.5 stage, 3:4 camera: the camera is wider, its sides are cut off.
        // Swift: visible = (390/845) / 0.75, offset = (1 - visible) / 2, x' = (x - offset) / visible * 390.
        val (x1, y1) = SurfaceHandPlay.screenPoint(0.5, 0.25, 390.0, 845.0, 0.75)
        assertEquals(195.0, x1, 1e-9)
        assertEquals(211.25, y1, 1e-9)
        val (x2, _) = SurfaceHandPlay.screenPoint(0.2, 0.0, 390.0, 845.0, 0.75)
        assertEquals(4.875, x2, 1e-9)
        // Wide stage, 3:4 camera: top and bottom are cut off instead.
        val (x3, y3) = SurfaceHandPlay.screenPoint(0.25, 0.4, 800.0, 400.0, 0.75)
        assertEquals(200.0, x3, 1e-9)
        assertEquals(93.333333333, y3, 1e-6)
        // Equal aspects map straight through; an empty stage maps to the origin.
        assertEquals(30.0 to 60.0, SurfaceHandPlay.screenPoint(0.3, 0.6, 100.0, 100.0, 1.0))
        assertEquals(0.0 to 0.0, SurfaceHandPlay.screenPoint(0.3, 0.6, 0.0, 100.0, 1.0))
    }

    @Test
    fun aTickPlaysThePlayer() {
        val (player, sink) = SurfaceTestSupport.player("scale-keys")
        player.setStage(390.0, 845.0)
        val play = SurfaceHandPlay()
        // The pinch lands on the middle key of the play area: (14 + 181, 100 + 300) on the stage.
        val hand = hand(0.9, x = 195.0 / 390.0, y = 400.0 / 845.0)
        play.tick(player, player.layout!!, HandsState(right = hand), videoAspect = 390.0 / 845.0)
        assertEquals(listOf("on:65"), sink.notes) // the fourth key: degree 3 = F
        assertTrue(player.isActive("hand-right"))
        assertEquals(listOf(195f to 400f), player.handCursors.value)
        play.tick(player, player.layout!!, HandsState(), videoAspect = 390.0 / 845.0)
        assertEquals(listOf("off:inst-hand-right-0"), sink.offs)
        assertEquals(emptyList<Pair<Float, Float>>(), player.handCursors.value)
    }
}
