package com.handstrudel.ui.social.feed

import com.handstrudel.app.AppAnalyticsEvent
import com.handstrudel.app.Funnel
import com.handstrudel.app.FunnelRecorder
import com.handstrudel.models.SoundSetup
import com.handstrudel.social.DailySoundDecodingTest
import com.handstrudel.ui.social.daily.playTodaysSound
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The taps that start a shared sound, against a recording [FunnelRecorder]: each is counted
 * once, before the sound is started (iOS `Funnel.playThisSoundTapped(); onPlay(.preset(setup))`
 * in the post sheet, the sound page and the play-along source card; `daily_sound_opened` on the
 * daily card's button).
 */
class PlayThisSoundTest {
    private val setup = SoundSetup.decode(DailySoundDecodingTest.SETUP)
    private val log = mutableListOf<String>()

    init {
        Funnel.recorder = object : FunnelRecorder {
            override fun record(event: AppAnalyticsEvent, detail: String?) {
                log += if (detail == null) event.raw else "${event.raw}:$detail"
            }
        }
    }

    @After fun restore() {
        Funnel.recorder = FunnelRecorder.None
    }

    @Test fun playThisSoundCountsTheTapThenStartsTheSound() {
        playThisSound(setup) { log += "start $it" }
        assertEquals(listOf("play_this_sound_tapped", "start ${PerformanceStart.Preset(setup)}"), log)
    }

    @Test fun playTodaysSoundCountsTheTapThenStartsTheSound() {
        playTodaysSound(setup) { log += "start $it" }
        assertEquals(listOf("daily_sound_opened", "start ${PerformanceStart.Preset(setup)}"), log)
    }

    @Test fun everyTapIsCounted() {
        repeat(3) { playThisSound(setup) {} }
        playTodaysSound(setup) {}
        assertEquals(listOf("play_this_sound_tapped", "play_this_sound_tapped", "play_this_sound_tapped", "daily_sound_opened"), log)
    }
}
