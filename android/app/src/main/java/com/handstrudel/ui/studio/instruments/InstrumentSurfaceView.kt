package com.handstrudel.ui.studio.instruments

import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.LongState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.handstrudel.instruments.InstrumentLayout
import com.handstrudel.instruments.InstrumentSurfaceGeometry
import com.handstrudel.instruments.ZoneShape
import com.handstrudel.instruments.surface.InstrumentMusic
import com.handstrudel.instruments.surface.InstrumentMusicContext
import com.handstrudel.instruments.surface.InstrumentSurfacePlayer
import com.handstrudel.ui.theme.LocalStudioPalette
import com.handstrudel.ui.theme.StudioFonts
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

// Owner: surfaces (docs/android-1.0.3-parity.md 1.2 "Rendering"). Port of
// `iOS/Views/InstrumentSurfaceView.swift`: `InstrumentSurfaceView` (the canvas),
// `InstrumentTouchLayer` / `InstrumentTouchView` (multitouch and the play area) and
// `InstrumentZoneElement` (one accessibility node per zone). `EngineNoteLogProbe` is not ported.
//
// The player and the geometry work in dp; this file is the only place that knows about pixels.
// The numbers live in `SurfaceMetrics`.

/**
 * Draws and plays any format 2 instrument (`InstrumentLayout`): every zone from
 * `InstrumentSurfaceGeometry`, lit while touched, pinched or latched, with the instrument's
 * named palette, effect and label style. A multitouch layer over the play area feeds touches to
 * [player]; hand tracking feeds it through `InstrumentSurfaceModeController`.
 *
 * [enabled] is the stage's `touchEnabled`: while it is false no new touch is taken, and when it
 * turns false every finger on the surface is lifted.
 */
@Composable
fun InstrumentSurfaceView(player: InstrumentSurfacePlayer, enabled: Boolean, modifier: Modifier = Modifier) {
    val instrument by player.instrument.collectAsState()
    val layout = instrument?.layout
    val density = LocalDensity.current
    val safeTop = WindowInsets.statusBars.getTop(density) / density.density.toDouble()
    val safeBottom = WindowInsets.navigationBars.getBottom(density) / density.density.toDouble()
    val touches = remember(player) { SurfaceTouches() }

    BoxWithConstraints(modifier) {
        val stageWidth = maxWidth.value.toDouble()
        val stageHeight = maxHeight.value.toDouble()
        // iOS `updatePlayRect()`: the player hit-tests and the hands are mapped in this area.
        SideEffect {
            if (stageWidth > 0 && stageWidth.isFinite() && stageHeight.isFinite()) {
                val rect = SurfaceMetrics.playRect(stageWidth, stageHeight, safeTop, safeBottom)
                player.setStage(stageWidth, stageHeight)
                player.setPlayRect(rect.left, rect.top, rect.width, rect.height)
            }
        }
        if (layout != null) {
            // iOS `TimelineView(.animation(paused: !animates(layout)))`: a frame clock only for
            // surfaces that move. Everything else redraws when the player's state changes.
            val animates = SurfaceMetrics.animates(layout)
            val frame = remember { mutableLongStateOf(0L) }
            if (animates) {
                LaunchedEffect(Unit) {
                    while (true) withFrameNanos { frame.longValue = it }
                }
            }
            SurfaceCanvas(player, layout, if (animates) frame else null, Modifier.fillMaxSize())
            SurfaceTouchLayer(player, enabled, touches)
            SurfaceZoneNodes(
                player, layout, enabled, touches,
                frame = if (layout.surface.type == InstrumentLayout.SurfaceType.ORBS) frame else null,
            )
        }
    }
}

// ---- Drawing ----

@Composable
private fun SurfaceCanvas(player: InstrumentSurfacePlayer, layout: InstrumentLayout, frame: LongState?, modifier: Modifier) {
    val activeZones by player.activeZones.collectAsState()
    val latchedZones by player.latchedZones.collectAsState()
    val heldChordDegree by player.heldChordDegree.collectAsState()
    val cursors by player.handCursors.collectAsState()
    val rect by player.playRect.collectAsState()
    val music by player.contextFlow.collectAsState()
    val palette = LocalStudioPalette.current
    val colors = remember(layout.visuals.palette, palette) { InstrumentPalette.colors(layout.visuals.palette, palette) }
    val geometry = remember(layout, rect) { InstrumentSurfaceGeometry(layout, rect.left, rect.top, rect.width, rect.height) }
    val measurer = rememberTextMeasurer(cacheSize = 64)
    val glowPaint = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL } }

    Canvas(modifier) {
        frame?.longValue // Redraw on every frame while the surface animates.
        if (!(rect.width > 0)) return@Canvas
        val time = player.clock()
        for (index in layout.zones.indices) {
            val zone = layout.zones[index]
            val shape = geometry.shape(index, time)
            val color = InstrumentPalette.color(colors, zone, index)
            val since = activeZones[index]
            drawZone(
                zone, shape, color,
                since = since, latched = index in latchedZones, time = time, effect = layout.visuals.effect, glowPaint = glowPaint,
            )
            val label = InstrumentMusic.label(zone, layout.visuals.labels, heldChordDegree, music)
            if (label.isNotEmpty()) drawLabel(measurer, label, shape)
        }
        val d = density
        for ((x, y) in cursors) {
            drawCircle(
                Color.White.copy(alpha = SurfaceMetrics.CURSOR_ALPHA),
                radius = (SurfaceMetrics.CURSOR_RADIUS * d).toFloat(),
                center = Offset(x * d, y * d),
                style = Stroke((SurfaceMetrics.CURSOR_WIDTH * d).toFloat()),
            )
        }
    }
}

/** iOS `color.opacity(_:)`. */
private fun Color.faded(by: Float): Color = copy(alpha = alpha * by)

private fun dash(pattern: List<Double>, d: Float): PathEffect =
    PathEffect.dashPathEffect(FloatArray(pattern.size) { (pattern[it] * d).toFloat() })

private fun DrawScope.drawZone(
    zone: InstrumentLayout.Zone,
    shape: ZoneShape,
    color: Color,
    since: Double?,
    latched: Boolean,
    time: Double,
    effect: InstrumentLayout.Effect,
    glowPaint: Paint,
) {
    val d = density
    val active = since != null
    val path = zonePath(SurfaceMetrics.drawn(shape), d)

    if (active && effect == InstrumentLayout.Effect.GLOW) {
        // iOS: the path filled again on a layer with a blurred shadow of the zone's colour.
        glowPaint.color = color.faded(SurfaceMetrics.GLOW_FILL_ALPHA).toArgb()
        glowPaint.setShadowLayer(
            (SurfaceMetrics.GLOW_RADIUS * d).toFloat(), 0f, 0f, color.faded(SurfaceMetrics.GLOW_SHADOW_ALPHA).toArgb(),
        )
        drawIntoCanvas { it.nativeCanvas.drawPath(path.asAndroidPath(), glowPaint) }
    }
    drawPath(path, color.faded(SurfaceMetrics.fillAlpha(active)))
    drawPath(
        path, color.faded(SurfaceMetrics.strokeAlpha(active)),
        style = Stroke(
            width = (SurfaceMetrics.strokeWidth(active, latched) * d).toFloat(),
            pathEffect = if (latched) dash(SurfaceMetrics.LATCH_DASH, d) else null,
        ),
    )
    if (zone.hasOctaveBands) drawBands(shape)
    if (since != null && effect == InstrumentLayout.Effect.RIPPLE) {
        val ring = SurfaceMetrics.ripple(time, since, shape.minimumSide)
        drawCircle(
            color.faded(ring.alpha),
            radius = (ring.radius * d).toFloat(),
            center = Offset((shape.anchorX * d).toFloat(), (shape.anchorY * d).toFloat()),
            style = Stroke((SurfaceMetrics.RIPPLE_WIDTH * d).toFloat()),
        )
    }
    if (since != null && effect == InstrumentLayout.Effect.PARTICLES) {
        for (index in 0 until SurfaceMetrics.PARTICLE_COUNT) {
            val particle = SurfaceMetrics.particle(index, time, since, shape.minimumSide)
            drawCircle(
                color.faded(particle.alpha),
                radius = (particle.size / 2 * d).toFloat(),
                center = Offset(((shape.anchorX + particle.dx) * d).toFloat(), ((shape.anchorY + particle.dy) * d).toFloat()),
            )
        }
    }
    if (zone.role == InstrumentLayout.Role.EXPRESSION) {
        val hint = SurfaceMetrics.expressionHint(zone, shape.bounds)
        drawLine(
            Color.White.copy(alpha = SurfaceMetrics.EXPRESSION_HINT_ALPHA),
            start = Offset((hint.x1 * d).toFloat(), (hint.y1 * d).toFloat()),
            end = Offset((hint.x2 * d).toFloat(), (hint.y2 * d).toFloat()),
            strokeWidth = 2 * d,
            cap = StrokeCap.Round,
            pathEffect = dash(SurfaceMetrics.EXPRESSION_HINT_DASH, d),
        )
    }
}

/** The outline of an already inset shape (`SurfaceMetrics.drawn`), in pixels. */
private fun zonePath(shape: ZoneShape, d: Float): Path = Path().apply {
    when (shape) {
        is ZoneShape.Rect -> addRoundRect(
            RoundRect(
                left = (shape.left * d).toFloat(), top = (shape.top * d).toFloat(),
                right = ((shape.left + shape.width) * d).toFloat(), bottom = ((shape.top + shape.height) * d).toFloat(),
                cornerRadius = CornerRadius((shape.corner * d).toFloat()),
            ),
        )
        is ZoneShape.Circle -> addOval(
            Rect(center = Offset((shape.cx * d).toFloat(), (shape.cy * d).toFloat()), radius = (shape.radius * d).toFloat()),
        )
        is ZoneShape.Wedge -> {
            val center = Offset((shape.cx * d).toFloat(), (shape.cy * d).toFloat())
            val from = SurfaceMetrics.canvasDegrees(shape.start)
            val sweep = Math.toDegrees(shape.end - shape.start).toFloat()
            // The outer rim clockwise, then back along the inner rim, like iOS `wedgePath`.
            arcTo(Rect(center, (shape.outer * d).toFloat()), from, sweep, forceMoveTo = true)
            if (shape.inner > 0) {
                arcTo(Rect(center, (shape.inner * d).toFloat()), from + sweep, -sweep, forceMoveTo = false)
            } else {
                lineTo(center.x, center.y)
            }
            close()
        }
    }
}

/** iOS `drawBands`: dashed lines where a banded zone's octave bands begin. */
private fun DrawScope.drawBands(shape: ZoneShape) {
    val d = density
    val lines = Path()
    when (shape) {
        is ZoneShape.Rect, is ZoneShape.Circle -> for (line in SurfaceMetrics.bandLines(shape.bounds)) {
            lines.moveTo((line.x1 * d).toFloat(), (line.y1 * d).toFloat())
            lines.lineTo((line.x2 * d).toFloat(), (line.y2 * d).toFloat())
        }
        is ZoneShape.Wedge -> {
            val center = Offset((shape.cx * d).toFloat(), (shape.cy * d).toFloat())
            val (first, second) = SurfaceMetrics.bandRadii(shape)
            val from = Math.toDegrees(shape.start - Math.PI / 2 + SurfaceMetrics.BAND_ARC_MARGIN).toFloat()
            val to = Math.toDegrees(shape.end - Math.PI / 2 - SurfaceMetrics.BAND_ARC_MARGIN).toFloat()
            // The same path operations as iOS, which moves to the far end of the second arc
            // after each arc: the second arc is joined to that point by a straight line.
            val (endX, endY) = SurfaceMetrics.wedgePoint(shape.cx, shape.cy, second, shape.end)
            lines.arcTo(Rect(center, (first * d).toFloat()), from, to - from, forceMoveTo = true)
            lines.moveTo((endX * d).toFloat(), (endY * d).toFloat())
            lines.arcTo(Rect(center, (second * d).toFloat()), from, to - from, forceMoveTo = false)
        }
    }
    drawPath(
        lines, Color.White.copy(alpha = SurfaceMetrics.BAND_LINE_ALPHA),
        style = Stroke(width = 1 * d, pathEffect = dash(SurfaceMetrics.BAND_DASH, d)),
    )
}

/** The zone's label, centred on its anchor: bold rounded white with a soft shadow. */
private fun DrawScope.drawLabel(measurer: TextMeasurer, label: String, shape: ZoneShape) {
    val d = density
    val text = measurer.measure(
        label,
        TextStyle(
            fontSize = SurfaceMetrics.labelSize(shape.minimumSide).sp,
            fontWeight = FontWeight.Bold,
            fontFamily = StudioFonts.Rounded,
            color = Color.White,
            shadow = Shadow(Color.Black.copy(alpha = 0.75f), offset = Offset(0f, 1 * d), blurRadius = 2 * d),
        ),
        softWrap = false,
    )
    drawText(
        text,
        topLeft = Offset(
            (shape.anchorX * d).toFloat() - text.size.width / 2f,
            (shape.anchorY * d).toFloat() - text.size.height / 2f,
        ),
    )
}

// ---- Touch ----

/**
 * iOS `InstrumentTouchView`: each finger is a contact that plays the zone under it and re-plays
 * when it slides into another zone. The layer covers only the play area, so the studio's
 * controls keep their touches; a finger that started inside keeps playing when it slides out.
 */
@Composable
private fun SurfaceTouchLayer(player: InstrumentSurfacePlayer, enabled: Boolean, touches: SurfaceTouches) {
    val rect by player.playRect.collectAsState()
    if (!(rect.width > 0) || !(rect.height > 0)) return
    val origin = rememberUpdatedState(rect)
    Box(
        Modifier
            .offset(rect.left.dp, rect.top.dp)
            .size(rect.width.dp, rect.height.dp)
            .then(
                if (!enabled) Modifier else Modifier.pointerInput(player, touches) {
                    try {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent()
                                for (change in event.changes) {
                                    val pointer = change.id.value
                                    val x = origin.value.left + change.position.x / density
                                    val y = origin.value.top + change.position.y / density
                                    if (change.pressed) {
                                        val id = touches.id(pointer)
                                        if (id != null) {
                                            player.move(id, x, y)
                                        } else if (change.changedToDownIgnoreConsumed()) {
                                            player.begin(touches.began(pointer), x, y)
                                        }
                                        change.consume()
                                    } else {
                                        touches.ended(pointer)?.let { player.end(it) }
                                    }
                                }
                            }
                        }
                    } finally {
                        // The layer went away or play was disabled (iOS `liftAll()`).
                        touches.liftAll().forEach { player.end(it) }
                    }
                },
            ),
    )
}

// ---- Accessibility ----

/**
 * iOS `InstrumentZoneElement`: one node per zone for TalkBack and UI tests, a small square at
 * the zone's anchor that follows moving orbs ([frame] is the frame clock for those). The nodes
 * carry semantics only, no pointer input, so fingers still reach the touch layer under them.
 * A click plays the zone like a short tap; iOS gets the same from VoiceOver's synthesised tap.
 */
@Composable
private fun SurfaceZoneNodes(
    player: InstrumentSurfacePlayer,
    layout: InstrumentLayout,
    enabled: Boolean,
    touches: SurfaceTouches,
    frame: LongState?,
) {
    val rect by player.playRect.collectAsState()
    val heldChordDegree by player.heldChordDegree.collectAsState()
    val music by player.contextFlow.collectAsState()
    if (!(rect.width > 0)) return
    val geometry = remember(layout, rect) { InstrumentSurfaceGeometry(layout, rect.left, rect.top, rect.width, rect.height) }
    val scope = rememberCoroutineScope()
    val canPlay = rememberUpdatedState(enabled)

    for (index in layout.zones.indices) {
        val zone = layout.zones[index]
        ZoneNode(
            index = index,
            label = SurfaceMetrics.accessibilityLabel(zone, heldChordDegree, music),
            sound = InstrumentMusic.soundDescription(zone, heldChordDegree, music),
            shape = { geometry.shape(index, player.clock()) },
            frame = frame,
            onPlay = {
                // iOS takes a tap only while the surface is enabled (`touchesBegan`).
                if (canPlay.value) {
                    val shape = geometry.shape(index, player.clock())
                    val id = touches.newId()
                    player.begin(id, shape.anchorX, shape.anchorY)
                    scope.launch {
                        try {
                            delay(SurfaceMetrics.TAP_MILLIS)
                        } finally {
                            player.end(id)
                        }
                    }
                }
            },
        )
    }
}

@Composable
private fun ZoneNode(index: Int, label: String, sound: String, shape: () -> ZoneShape, frame: LongState?, onPlay: () -> Unit) {
    Box(
        Modifier
            .layout { measurable, _ ->
                frame?.longValue // Orbs move: place the node again on every frame.
                val current = shape()
                val side = SurfaceMetrics.accessibilitySide(current.minimumSide)
                val pixels = (side * density).roundToInt().coerceAtLeast(0)
                val placeable = measurable.measure(Constraints.fixed(pixels, pixels))
                layout(pixels, pixels) {
                    placeable.place(
                        ((current.anchorX - side / 2) * density).roundToInt(),
                        ((current.anchorY - side / 2) * density).roundToInt(),
                    )
                }
            }
            .testTag(SurfaceMetrics.zoneTag(index))
            .semantics {
                contentDescription = label
                stateDescription = sound
                role = Role.Button
                // TalkBack reads this as "Double-tap to play".
                onClick(label = "play") {
                    onPlay()
                    true
                }
            },
    )
}
