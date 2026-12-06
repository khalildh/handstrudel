package com.handstrudel.instruments.surface

import com.handstrudel.engine.HandData
import com.handstrudel.engine.HandsState
import com.handstrudel.engine.PinchDetector
import com.handstrudel.instruments.InstrumentLayout

// Owner: surfaces (docs/android-1.0.3-parity.md 1.2 "Hand play", 2.2). The decisions of
// `InstrumentSurfaceModeController.tick` in `iOS/Engine/InstrumentSurfacePlayer.swift`, kept
// apart from the engine so they are tested on the JVM: hands in, player calls out.
// `engine/modes/InstrumentSurfaceModeController.kt` applies them every frame.

/**
 * Runs a format 2 instrument from the camera: each hand's pinch point is a cursor on the stage;
 * pinching (or hovering, per the instrument) inside a zone plays it, and the instrument's
 * gestures drive its expression parameters. Main thread only; holds the two pinch detectors.
 */
class SurfaceHandPlay {
    /** One call on the player, in the order iOS makes them. */
    sealed interface Call {
        data class Begin(val id: String, val x: Double, val y: Double, val hand: InstrumentLayout.Hand) : Call
        data class Move(val id: String, val x: Double, val y: Double) : Call
        data class End(val id: String) : Call
        data class Expression(val parameter: InstrumentLayout.Expression, val value: Double) : Call

        fun applyTo(player: InstrumentSurfacePlayer) = when (this) {
            is Begin -> player.begin(id, x, y, hand)
            is Move -> player.move(id, x, y)
            is End -> player.end(id)
            is Expression -> player.setExpression(parameter, value)
        }
    }

    /** One frame: the player calls, and where the tracked hands' cursors are (dp, left hand first). */
    data class Frame(val calls: List<Call>, val cursors: List<Pair<Float, Float>>)

    private val leftPinch = PinchDetector()
    private val rightPinch = PinchDetector()

    /**
     * One frame of hand play for [layout]. [stageWidth] and [stageHeight] are the stage the
     * surface is drawn on (dp); [videoAspect] is the camera frame's width over height.
     * [isActive] answers whether a contact id is down on the player (hover play asks it).
     */
    fun frame(
        layout: InstrumentLayout,
        hands: HandsState,
        stageWidth: Double,
        stageHeight: Double,
        videoAspect: Double,
        isActive: (String) -> Boolean,
    ): Frame {
        val calls = ArrayList<Call>(4)
        val cursors = ArrayList<Pair<Float, Float>>(2)
        for (side in SIDES) {
            val left = side == InstrumentLayout.Hand.LEFT
            val id = contactId(side)
            val hand: HandData? = if (left) hands.left else hands.right
            if (hand == null) {
                if (left) leftPinch.release() else rightPinch.release()
                calls += Call.End(id)
                continue
            }
            val (x, y) = screenPoint(hand.pinchX, hand.pinchY, stageWidth, stageHeight, videoAspect)
            cursors += x.toFloat() to y.toFloat()
            when (layout.gestures.play) {
                InstrumentLayout.Play.PINCH -> when (if (left) leftPinch.update(hand.pinch) else rightPinch.update(hand.pinch)) {
                    PinchDetector.Phase.BEGAN -> calls += Call.Begin(id, x, y, side)
                    PinchDetector.Phase.HELD -> calls += Call.Move(id, x, y)
                    PinchDetector.Phase.ENDED -> calls += Call.End(id)
                    PinchDetector.Phase.IDLE -> Unit
                }
                InstrumentLayout.Play.HOVER ->
                    calls += if (isActive(id)) Call.Move(id, x, y) else Call.Begin(id, x, y, side)
            }
            for (gesture in layout.gestures.expressions) {
                if (gesture.hand.raw != side.raw) continue
                val value = hand.value(gesture.input.raw) ?: 0.0
                // Swift's `min(1, max(0, value))` turns NaN into 0.
                val raw = if (value.isNaN()) 0.0 else value.coerceIn(0.0, 1.0)
                calls += Call.Expression(gesture.parameter, if (gesture.invert == true) 1 - raw else raw)
            }
        }
        return Frame(calls, cursors)
    }

    /** One frame applied to [player]: its calls, then the cursors. */
    fun tick(player: InstrumentSurfacePlayer, layout: InstrumentLayout, hands: HandsState, videoAspect: Double) {
        val frame = frame(layout, hands, player.stageWidth, player.stageHeight, videoAspect, player::isActive)
        for (call in frame.calls) call.applyTo(player)
        player.setHandCursors(frame.cursors)
    }

    companion object {
        private val SIDES = listOf(InstrumentLayout.Hand.LEFT, InstrumentLayout.Hand.RIGHT)

        /** The player contact a tracked hand plays with: `hand-left`, `hand-right`. */
        fun contactId(hand: InstrumentLayout.Hand): String = "hand-${hand.raw}"

        /**
         * iOS `screenPoint(x:y:screen:videoAspect:)`: camera coordinates (0…1, as the hand
         * overlay draws them) to stage points, with the video aspect-filled to the stage.
         */
        fun screenPoint(x: Double, y: Double, stageWidth: Double, stageHeight: Double, videoAspect: Double): Pair<Double, Double> {
            if (!(stageWidth > 0) || !(stageHeight > 0)) return 0.0 to 0.0
            val screenAspect = stageWidth / stageHeight
            if (videoAspect > screenAspect) {
                val visible = screenAspect / videoAspect
                val offset = (1 - visible) / 2
                return (x - offset) / visible * stageWidth to y * stageHeight
            }
            val visible = videoAspect / screenAspect
            val offset = (1 - visible) / 2
            return x * stageWidth to (y - offset) / visible * stageHeight
        }
    }
}
