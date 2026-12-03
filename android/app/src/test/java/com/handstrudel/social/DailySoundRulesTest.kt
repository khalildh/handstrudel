package com.handstrudel.social

import com.handstrudel.models.HAND_THEMES
import com.handstrudel.models.MusicKey
import com.handstrudel.models.Scale
import com.handstrudel.models.ScaleSelection
import com.handstrudel.models.SoundSetup
import com.handstrudel.models.SoundSetupMode
import com.handstrudel.social.daily.DailySoundFormat
import com.handstrudel.social.daily.DailySoundText
import com.handstrudel.social.daily.DailyStreak
import com.handstrudel.social.daily.isSameDailySound
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale

/** The "same sound" rule and the card's copy (iOS `DailySound.swift`, `DailySoundCard.swift`). */
class DailySoundRulesTest {
    private fun setup(
        instrument: String = "grand_piano",
        key: MusicKey = MusicKey.Eb,
        scale: Scale = Scale.MAJOR,
        progression: String = "pop",
        mode: SoundSetupMode = SoundSetupMode.SCALE_CHORD_MELODY,
        bpm: Double = 96.0,
        useSoundFont: Boolean = true,
        waveform: String = "sine",
        customDegrees: List<Int>? = if (progression == "custom") listOf(0, 3, 4) else null,
    ) = SoundSetup(
        instrument = instrument, waveform = waveform, key = key, scale = ScaleSelection.BuiltIn(scale),
        progression = progression, customDegrees = customDegrees, mode = mode, bpm = bpm, useSoundFont = useSoundFont,
        autoStrum = false, padVolume = 0.3, gridOctave = 3, gridRange = 2,
    )

    private fun streak(
        current: Int = 0,
        postedToday: Boolean = false,
        alive: Boolean = false,
        freezeCovering: List<String> = emptyList(),
        freezeAvailable: Boolean = true,
        freezeUsedOn: String? = null,
    ) = DailyStreak(
        current = current, best = current, postedToday = postedToday, alive = alive, freezeCovering = freezeCovering,
        freezeAvailable = freezeAvailable, freezeUsedOn = freezeUsedOn,
    )

    @Test fun takeMatchingIgnoresTempoModeAndTheInactiveSynth() {
        val featured = setup()
        assertTrue(setup(mode = SoundSetupMode.RADIAL_CHORD_MELODY, bpm = 140.0, waveform = "pluck").isSameDailySound(featured))
        assertFalse(setup(instrument = "violin").isSameDailySound(featured))
        assertFalse(setup(key = MusicKey.E).isSameDailySound(featured))
        assertFalse(setup(scale = Scale.MINOR).isSameDailySound(featured))
        assertFalse(setup(progression = "jazz").isSameDailySound(featured))
        assertFalse(setup(useSoundFont = false).isSameDailySound(featured))
        val synth = setup(instrument = "violin", useSoundFont = false, waveform = "kalimba")
        assertTrue(setup(instrument = "choir", useSoundFont = false, waveform = "kalimba").isSameDailySound(synth))
        assertFalse(setup(instrument = "violin", useSoundFont = false, waveform = "sine").isSameDailySound(synth))
    }

    @Test fun customProgressionsMustShareTheirDegrees() {
        val featured = setup(progression = "custom")
        assertTrue(setup(progression = "custom", bpm = 70.0).isSameDailySound(featured))
        assertFalse(setup(progression = "custom", customDegrees = listOf(0, 4, 5)).isSameDailySound(featured))
        assertFalse(setup(progression = "custom", customDegrees = null).isSameDailySound(featured))
        // Left-over degrees on a named progression don't matter.
        assertTrue(setup(customDegrees = listOf(1, 2)).isSameDailySound(setup()))
    }

    @Test fun timeLeftFormatting() {
        assertEquals("5h 12m", DailySoundFormat.timeLeft(5 * 3600 + 12 * 60 + 30.0))
        assertEquals("48m", DailySoundFormat.timeLeft(48 * 60.0))
        assertEquals("1h 0m", DailySoundFormat.timeLeft(3600.0))
        assertEquals("1m", DailySoundFormat.timeLeft(60.0))
        assertEquals("under a minute", DailySoundFormat.timeLeft(59.9))
        assertEquals("under a minute", DailySoundFormat.timeLeft(20.0))
        assertEquals("under a minute", DailySoundFormat.timeLeft(0.0))
    }

    @Test fun weekdaysComeFromTheUtcDay() {
        assertEquals("Thursday", DailySoundFormat.weekday("2026-11-19", Locale.US))
        assertEquals("Saturday", DailySoundFormat.weekday("2026-11-21", Locale.US))
        assertNull(DailySoundFormat.weekday("Thursday", Locale.US))
        assertNull(DailySoundFormat.weekday("2026-13-40", Locale.US))
    }

    @Test fun countdownAndPlayButtonCopy() {
        assertEquals("TODAY'S SOUND", DailySoundText.EYEBROW)
        assertEquals("New sound in 5h 12m", DailySoundText.countdown(5 * 3600 + 12 * 60.0))
        assertEquals("New sound in under a minute", DailySoundText.countdown(1.0))
        assertEquals("New sound ready", DailySoundText.countdown(0.0))
        assertEquals("Play today's sound", DailySoundText.playButton(locked = false))
        assertEquals("Unlock & play today's sound", DailySoundText.playButton(locked = true))
        assertEquals("Update HandStrudel to play today's sound.", DailySoundText.UPDATE_APP)
    }

    @Test fun takeCountCopy() {
        assertEquals("No takes yet today. Post the first one.", DailySoundText.takeCount(0, Locale.US))
        assertEquals("1 take today", DailySoundText.takeCount(1, Locale.US))
        assertEquals("2 takes today", DailySoundText.takeCount(2, Locale.US))
        assertEquals("1,234 takes today", DailySoundText.takeCount(1_234, Locale.US))
    }

    @Test fun streakTitles() {
        assertEquals("0-day streak", DailySoundText.streakTitle(0))
        assertEquals("1-day streak", DailySoundText.streakTitle(1))
        assertEquals("12-day streak", DailySoundText.streakTitle(12))
        assertEquals("Best 9", DailySoundText.best(9))
    }

    @Test fun statusLineForEachState() {
        assertEquals(
            "Today's take counted. Come back tomorrow.",
            DailySoundText.statusLine(streak(current = 3, postedToday = true, alive = true), 3600.0),
        )
        assertEquals(
            "Post a take in the next 5h 12m to keep your streak.",
            DailySoundText.statusLine(streak(current = 3, alive = true), 5 * 3600 + 12 * 60.0),
        )
        assertEquals(
            "Post a take in the next under a minute to keep your streak.",
            DailySoundText.statusLine(streak(current = 3, alive = true), 12.0),
        )
        assertEquals("Post a take today to keep your streak.", DailySoundText.statusLine(streak(current = 3, alive = true), null))
        val start = "Post a take on today's sound to start a streak."
        assertEquals(start, DailySoundText.statusLine(streak(current = 0, alive = true), 3600.0))
        assertEquals(start, DailySoundText.statusLine(streak(current = 3, alive = false), 3600.0))
        assertEquals(start, DailySoundText.START_STREAK)
        assertEquals("Sign in to keep a streak", DailySoundText.SIGN_IN)
    }

    @Test fun freezeLineForEachState() {
        assertEquals(
            "Your freeze is covering Friday. Post today to keep your streak.",
            DailySoundText.freezeLine(streak(freezeCovering = listOf("2026-11-19", "2026-11-20"), freezeUsedOn = "2026-11-18"), Locale.US),
        )
        assertEquals(
            "This week's freeze covered Thursday. It's back on Monday.",
            DailySoundText.freezeLine(streak(freezeUsedOn = "2026-11-19", freezeAvailable = false), Locale.US),
        )
        assertEquals(
            "1 freeze this week: one missed day won't reset your streak.",
            DailySoundText.freezeLine(streak(freezeAvailable = true), Locale.US),
        )
        assertEquals(
            "This week's freeze is used. It's back on Monday.",
            DailySoundText.freezeLine(streak(freezeAvailable = false), Locale.US),
        )
        // A day the app can't read is shown as the server sent it.
        assertEquals(
            "Your freeze is covering yesterday. Post today to keep your streak.",
            DailySoundText.freezeLine(streak(freezeCovering = listOf("yesterday")), Locale.US),
        )
    }

    @Test fun milestoneLineForEachBadge() {
        assertEquals(listOf(3, 7, 30), DailyStreak.MILESTONES)
        assertEquals("3 more days to the 3-day badge.", DailySoundText.milestoneLine(3, current = 0))
        assertEquals("1 more day to the 3-day badge.", DailySoundText.milestoneLine(3, current = 2))
        assertEquals(
            "4 more days to the 7-day badge and a week of a HandStrudel+ hand theme.",
            DailySoundText.milestoneLine(7, current = 3),
        )
        assertEquals(
            "1 more day to the 7-day badge and a week of a HandStrudel+ hand theme.",
            DailySoundText.milestoneLine(7, current = 6),
        )
        assertEquals("23 more days to the 30-day badge.", DailySoundText.milestoneLine(30, current = 7))
        assertEquals("1 more day to the 30-day badge.", DailySoundText.milestoneLine(30, current = 29))
    }

    @Test fun themeLoanLine() {
        val royal = HAND_THEMES.first { it.id == "purple_gold" }
        assertEquals(
            "Royal hand theme unlocked until Nov 28, 2026",
            DailySoundText.themeLoan(royal, Instant.parse("2026-11-28T18:00:00Z"), ZoneOffset.UTC, Locale.US),
        )
        // The date is the player's own day: 18:00 UTC is already the 29th in Auckland.
        assertEquals(
            "Royal hand theme unlocked until Nov 29, 2026",
            DailySoundText.themeLoan(royal, Instant.parse("2026-11-28T18:00:00Z"), ZoneOffset.ofHours(13), Locale.US),
        )
        assertEquals("Dec 5, 2026", DailySoundFormat.abbreviatedDate(Instant.parse("2026-12-05T00:00:00Z"), ZoneOffset.UTC, Locale.US))
    }

    @Test fun theLoanDateIsWrittenInTheOrderOfThePlayersRegion() {
        // iOS `.formatted(date: .abbreviated, time: .omitted)`: day first in the UK, not the US order.
        val royal = HAND_THEMES.first { it.id == "purple_gold" }
        val end = Instant.parse("2026-11-28T18:00:00Z")
        assertEquals("28 Nov 2026", DailySoundFormat.abbreviatedDate(end, ZoneOffset.UTC, Locale.UK))
        assertEquals("Royal hand theme unlocked until 28 Nov 2026", DailySoundText.themeLoan(royal, end, ZoneOffset.UTC, Locale.UK))
        assertEquals("Nov 28, 2026", DailySoundFormat.abbreviatedDate(end, ZoneOffset.UTC, Locale.US))
    }

    @Test fun badgeAndProfileCopy() {
        assertEquals("No streak badges yet", DailySoundText.badgesLabel(emptyList()))
        assertEquals("Streak badges: 3 days", DailySoundText.badgesLabel(listOf(3)))
        assertEquals("Streak badges: 3 days, 7 days", DailySoundText.badgesLabel(listOf(3, 7)))
        assertEquals("5-day streak", DailySoundText.profileStreak(5))
        assertEquals("1-day streak", DailySoundText.profileStreak(1))
        assertEquals("No streak today", DailySoundText.profileStreak(0))
    }

    @Test fun composerHintCopy() {
        assertEquals("Uses today's sound: this take counts toward your streak.", DailySoundText.takeHint(sharesPreset = true))
        assertEquals("Share the playable preset for this take to count toward your streak.", DailySoundText.takeHint(sharesPreset = false))
    }
}
