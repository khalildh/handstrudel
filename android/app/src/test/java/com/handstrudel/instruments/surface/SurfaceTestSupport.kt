package com.handstrudel.instruments.surface

import com.handstrudel.instruments.InstrumentLayout
import com.handstrudel.instruments.InstrumentTestSupport
import com.handstrudel.models.MusicKey
import com.handstrudel.models.Scale
import com.handstrudel.models.ScaleSelection
import java.util.Locale

// Owner: surfaces. Helpers for the surface tests: a recording sink like iOS
// `InstrumentLayoutTests.RecordingSink`, and players loaded with the starter instruments read
// from the repo's `shared/instruments/library` (through format's `InstrumentTestSupport`).

/** iOS `RecordingSink`: every call as text, in order. */
internal class RecordingSink : InstrumentSoundSink {
    val events = ArrayList<String>()

    /** Every call with its full arguments, for voice names, velocities and durations. */
    val calls = ArrayList<String>()

    override fun noteOn(voice: String, midi: Int, velocity: Double) {
        events += "on:$midi"
        calls += "on:$voice:$midi:$velocity"
    }

    override fun noteOff(voice: String) {
        events += "off:$voice"
        calls += "off:$voice"
    }

    override fun oneShot(midis: List<Int>, velocity: Double, duration: Double) {
        events += "play:" + midis.joinToString(",")
        calls += "play:${midis.joinToString(",")}:$velocity:$duration"
    }

    override fun drum(drum: InstrumentLayout.Drum) {
        events += "hit:${drum.raw}"
        calls += "hit:${drum.raw}"
    }

    override fun expression(parameter: InstrumentLayout.Expression, value: Double) {
        val text = "fx:${parameter.raw}=${String.format(Locale.US, "%.2f", value)}"
        events += text
        calls += "fx:${parameter.raw}=$value"
    }

    val notes: List<String> get() = events.filter { it.startsWith("on:") || it.startsWith("play:") }
    val offs: List<String> get() = events.filter { it.startsWith("off:") }
}

internal object SurfaceTestSupport {
    /** iOS `rect`: a phone-sized play area (the hit-test expectations are computed from it). */
    const val LEFT = 14.0
    const val TOP = 100.0
    const val WIDTH = 362.0
    const val HEIGHT = 600.0

    fun context(key: MusicKey = MusicKey.C, scale: Scale = Scale.MAJOR, progression: List<Int> = listOf(0, 4, 5, 3)) =
        InstrumentMusicContext(key, ScaleSelection.BuiltIn(scale), progression)

    /** iOS `player(_:key:scale:)`: a player on the starter instrument `name` with a recording sink. */
    fun player(name: String, key: MusicKey = MusicKey.C, scale: Scale = Scale.MAJOR): Pair<InstrumentSurfacePlayer, RecordingSink> {
        val player = InstrumentSurfacePlayer()
        val sink = RecordingSink()
        player.sink = sink
        player.clock = { 0.0 }
        player.setPlayRect(LEFT, TOP, WIDTH, HEIGHT)
        player.context = context(key, scale)
        player.load(InstrumentTestSupport.library(name))
        return player to sink
    }

    /** iOS `center(_:_:)`: the anchor of a zone. */
    fun center(player: InstrumentSurfacePlayer, zone: Int): Pair<Double, Double> {
        val shape = checkNotNull(player.geometry) { "no instrument loaded" }.shape(zone)
        return shape.anchorX to shape.anchorY
    }

    fun InstrumentSurfacePlayer.begin(id: String, point: Pair<Double, Double>, hand: InstrumentLayout.Hand? = null) =
        begin(id, point.first, point.second, hand)

    fun InstrumentSurfacePlayer.move(id: String, point: Pair<Double, Double>) = move(id, point.first, point.second)
}
