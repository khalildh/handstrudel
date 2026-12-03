package com.handstrudel.social

import com.handstrudel.models.SoundSetupMode
import com.handstrudel.social.daily.DailySoundPayload
import com.handstrudel.social.daily.DailySoundService
import com.handstrudel.social.daily.DailyStreakProfile
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.SerializationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.time.Duration
import java.time.Instant

/** What `daily_sound_today` and `daily_streak_profile` return, as the app reads it (iOS `DailySoundTests`). */
class DailySoundDecodingTest {
    companion object {
        const val SETUP = """{"version": 1, "instrument": "grand_piano", "waveform": "sine", "key": "Eb", "scale": "Major",
                  "progression": "pop", "mode": "scalechordmelody", "bpm": 96, "useSoundFont": true,
                  "autoStrum": false, "padVolume": 0.3, "gridOctave": 3, "gridRange": 2}"""

        /** The payload of iOS `DailySoundTests.payloadJSON`. */
        val PAYLOAD = """
        {
          "day": "2026-11-21",
          "starts_at": "2026-11-21T00:00:00+00:00",
          "ends_at": "2026-11-22T00:00:00+00:00",
          "server_now": "2026-11-21T18:30:00.123456+00:00",
          "sound": {
            "setup": $SETUP,
            "title": null, "note": "Keep it slow.", "source": "auto",
            "video": {"id": "30000000-0000-0000-0000-000000000001", "user_id": "20000000-0000-0000-0000-000000000002",
                      "video_key": "videos/a/screened/b.mp4", "thumb_key": "thumbs/a/screened/b.jpg", "caption": "Evening loop",
                      "like_count": 4, "created_at": "2026-11-20T10:00:00.5+00:00", "username": "loopmaker"}
          },
          "take_count": 3,
          "takes": [
            {"id": "30000000-0000-0000-0000-000000000002", "user_id": "20000000-0000-0000-0000-000000000003",
             "video_key": "videos/c/screened/d.mp4", "thumb_key": "thumbs/c/screened/d.jpg", "caption": "",
             "like_count": 1, "created_at": "2026-11-21T09:00:00+00:00", "username": "cara"},
            {"id": "not-a-uuid"}
          ],
          "streak": {"current": 7, "best": 9, "posted_today": true, "alive": true, "freeze_covering": [],
                     "freeze_available": false, "freeze_used_on": "2026-11-19", "ends_at": "2026-11-23T00:00:00+00:00",
                     "badges": [3, 7], "next_milestone": 30,
                     "theme_grant": {"theme_id": "purple_gold", "expires_at": "2026-11-28T18:00:00+00:00"}}
        }
        """.trimIndent()

        private const val TIMES = """"day": "2026-11-21", "starts_at": "2026-11-21T00:00:00+00:00",
            "ends_at": "2026-11-22T00:00:00+00:00", "server_now": "2026-11-21T01:00:00+00:00""""

        fun payload(rest: String): DailySoundPayload = DailySoundPayload.decode("{$TIMES$rest}")
    }

    @Test fun decodesTheServerPayload() {
        val today = DailySoundPayload.decode(PAYLOAD)
        assertEquals("2026-11-21", today.day)
        assertEquals(Instant.parse("2026-11-21T00:00:00Z"), today.startsAt)
        assertEquals(5.5 * 3600, Duration.between(today.serverNow, today.endsAt).toMillis() / 1000.0, 1.0)
        assertEquals("Grand Piano", today.sound?.displayTitle)
        assertEquals(SoundSetupMode.SCALE_CHORD_MELODY, today.sound?.setup?.mode)
        assertEquals("Keep it slow.", today.sound?.note)
        assertEquals("auto", today.sound?.source)
        assertEquals("loopmaker", today.sound?.video?.username)
        assertEquals(3, today.takeCount)
        assertEquals("A malformed take is skipped, not fatal", listOf("cara"), today.takes.map { it.username })
        val streak = today.streak!!
        assertEquals(7, streak.current)
        assertEquals(9, streak.best)
        assertTrue(streak.postedToday)
        assertTrue(streak.alive)
        assertTrue(streak.freezeCovering.isEmpty())
        assertFalse(streak.freezeAvailable)
        assertEquals("2026-11-19", streak.freezeUsedOn)
        assertEquals(Instant.parse("2026-11-23T00:00:00Z"), streak.endsAt)
        assertEquals(listOf(3, 7), streak.badges)
        assertEquals(30, streak.nextMilestone)
        assertEquals("purple_gold", streak.themeGrant?.themeId)
        assertEquals(Instant.parse("2026-11-28T18:00:00Z"), streak.themeGrant?.expiresAt)
        assertEquals("Royal", streak.themeGrant?.theme?.name)
    }

    @Test fun aSignedOutPayloadHasNoStreakAndADayWithoutASoundHasNone() {
        val today = payload(""", "sound": null, "take_count": 0, "takes": [], "streak": null""")
        assertNull(today.sound)
        assertNull(today.streak)
        assertEquals(0, today.takeCount)
        assertTrue(today.takes.isEmpty())
    }

    @Test fun aNullPayloadOrOneWithoutItsTimesIsAnError() {
        for (body in listOf(
            "null", "", "[]",
            """{"day": "2026-11-21"}""",
            """{"day": "2026-11-21", "starts_at": "2026-11-21T00:00:00+00:00", "ends_at": "soon", "server_now": "2026-11-21T01:00:00+00:00"}""",
            """{"starts_at": "2026-11-21T00:00:00+00:00", "ends_at": "2026-11-22T00:00:00+00:00", "server_now": "2026-11-21T01:00:00+00:00"}""",
        )) {
            try {
                DailySoundPayload.decode(body)
                fail("Decoded: $body")
            } catch (_: SerializationException) {
            }
        }
    }

    @Test fun aSetupThisVersionCannotPlayLeavesTheCardWithoutAPlayButton() {
        for (setup in listOf(
            """{"version": 2, "instrument": "grand_piano"}""",
            SETUP.replace("grand_piano", "theremin_9000"),
            """"a string"""", "null", "[1, 2]",
        )) {
            val sound = payload(""", "sound": {"setup": $setup, "title": "Mystery", "note": null, "source": "scheduled", "video": null}""").sound
            assertNotNull(setup, sound)
            assertNull(setup, sound!!.setup)
            assertEquals("Mystery", sound.displayTitle)
            assertEquals("scheduled", sound.source)
            assertNull(sound.video)
            assertNull(sound.note)
        }
    }

    @Test fun theTitleFallsBackToTheInstrumentAndThenToTodaysSound() {
        fun title(title: String, setup: String = SETUP) =
            payload(""", "sound": {"setup": $setup, "title": $title}""").sound!!.displayTitle
        assertEquals("Friday keys", title(""""Friday keys""""))
        assertEquals("Grand Piano", title("null"))
        assertEquals("Grand Piano", title("""" \t """"))
        assertEquals("Today's sound", title("null", setup = "null"))
        assertEquals("Today's sound", title("""""""", setup = "{}"))
    }

    @Test fun missingOptionalFieldsUseTheirDefaults() {
        val today = payload(""", "sound": {"setup": $SETUP}, "streak": {}""")
        assertEquals(0, today.takeCount)
        assertTrue(today.takes.isEmpty())
        val sound = today.sound!!
        assertNotNull(sound.setup)
        assertNull(sound.title)
        assertEquals("auto", sound.source)
        val streak = today.streak!!
        assertEquals(0, streak.current)
        assertEquals(0, streak.best)
        assertFalse(streak.postedToday)
        assertFalse(streak.alive)
        assertTrue(streak.freezeCovering.isEmpty())
        assertFalse("iOS reads a missing freeze_available as false", streak.freezeAvailable)
        assertNull(streak.freezeUsedOn)
        assertNull(streak.endsAt)
        assertTrue(streak.badges.isEmpty())
        assertNull(streak.nextMilestone)
        assertNull(streak.themeGrant)
    }

    @Test fun aFeaturedPostThatDoesNotDecodeIsLeftOutAndAHalfGrantIsNoGrant() {
        val today = payload(
            """, "sound": {"setup": $SETUP, "video": {"id": "nope"}},
               "streak": {"current": 7, "freeze_covering": ["2026-11-19", "2026-11-20"],
                          "theme_grant": {"theme_id": "matrix"}}""",
        )
        assertNull(today.sound!!.video)
        assertEquals(listOf("2026-11-19", "2026-11-20"), today.streak!!.freezeCovering)
        assertNull(today.streak!!.themeGrant)
        val unknown = payload(""", "streak": {"theme_grant": {"theme_id": "aurora", "expires_at": "2026-11-28T18:00:00+00:00"}}""")
        assertEquals("aurora", unknown.streak!!.themeGrant?.themeId)
        assertNull("A theme this version doesn't have shows no loan line", unknown.streak!!.themeGrant?.theme)
    }

    @Test fun todayCallsTheRpcWithoutArguments() = runBlocking {
        val (rest, seen) = fakeRest { 200 to PAYLOAD }
        val today = DailySoundService(rest).today()
        assertEquals("POST", seen.single().method)
        assertEquals("/rpc/daily_sound_today", seen.single().path)
        assertEquals("{}", seen.single().body)
        assertEquals("2026-11-21", today.day)
    }

    @Test fun aNullDayFromTheServerFailsTheLoad() = runBlocking {
        val service = DailySoundService(fakeRest { 200 to "null" }.first)
        try {
            service.today()
            fail()
        } catch (_: SerializationException) {
        }
    }

    @Test fun profileStreakSendsTheUsernameAndReadsNullAsNoStreak() = runBlocking {
        val (rest, seen) = fakeRest { 200 to """{"current": 4, "best": 12, "badges": [3, 7]}""" }
        assertEquals(DailyStreakProfile(4, 12, listOf(3, 7)), DailySoundService(rest).profileStreak("ana"))
        assertEquals("/rpc/daily_streak_profile", seen.single().path)
        assertEquals("""{"target_username":"ana"}""", seen.single().body)
        assertNull(DailySoundService(fakeRest { 200 to "null" }.first).profileStreak("ana"))
        assertNull(DailySoundService(fakeRest { 200 to "" }.first).profileStreak("ana"))
        assertEquals(DailyStreakProfile(), DailySoundService(fakeRest { 200 to "{}" }.first).profileStreak("ana"))
    }
}
