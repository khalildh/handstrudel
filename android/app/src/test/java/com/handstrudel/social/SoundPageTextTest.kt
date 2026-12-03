package com.handstrudel.social

import com.handstrudel.social.data.RestJson
import com.handstrudel.social.sound.SoundPageRules
import com.handstrudel.social.sound.SoundPageText
import com.handstrudel.social.sound.SoundSummary
import com.handstrudel.social.sound.SoundTakeCount
import com.handstrudel.social.sound.SoundTakeOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import java.util.UUID

/** Ports of iOS `SoundPageTests.swift`, plus the page's reference, title and tile rules. */
class SoundPageTextTest {
    private val rhodes = ""","sound_setup":{"version":1,"instrument":"electric_piano_1","waveform":"sine","key":"C",
        "scale":"Minor","progression":"pop","mode":"soundfont","bpm":120,"useSoundFont":true,"autoStrum":false,
        "padVolume":0.3,"gridOctave":3,"gridRange":2}"""

    @Test fun feedRowShowsTheTakeCountOnlyWhenTheSoundHasCompany() {
        assertEquals("Rhodes · C Minor · 23 takes", SoundPageText.row("Rhodes", "C Minor", 23))
        assertEquals("Rhodes · C Minor", SoundPageText.row("Rhodes", "C Minor", 1))
        assertEquals("Rhodes · C Minor", SoundPageText.row("Rhodes", "C Minor", null))
        assertEquals("Grand Piano · 2 takes", SoundPageText.row("Grand Piano", null, 2))
        assertEquals("Sound", SoundPageText.row("Sound", null, 0))
    }

    @Test fun takeCountCopy() {
        assertEquals("1 take", SoundPageText.takes(1))
        assertEquals("142 takes", SoundPageText.takes(142))
        assertEquals("0 takes", SoundPageText.takes(0))
        assertEquals("1.2K takes", SoundPageText.takes(1_234))
        assertEquals("3.4M takes", SoundPageText.takes(3_400_000))
    }

    @Test fun summaryDecodesWithAndWithoutAVisibleOriginal() {
        val rows = RestJson.decodeFromString<List<SoundSummary>>("""
            [{"sound_id":"67000000-0000-0000-0000-000000000001","take_count":142,
              "original_video_id":"67000000-0000-0000-0000-000000000001"},
             {"sound_id":"67000000-0000-0000-0000-000000000002","take_count":3,"original_video_id":null},
             {"sound_id":"67000000-0000-0000-0000-000000000003","take_count":1}]
        """)
        assertEquals(142, rows[0].takeCount)
        assertEquals(rows[0].soundId, rows[0].originalVideoId)
        assertNull(rows[1].originalVideoId)
        assertNull(rows[2].originalVideoId)
    }

    @Test fun takeCountRowsDecodeAndIgnoreTheSoundId() {
        val rows = RestJson.decodeFromString<List<SoundTakeCount>>(
            """[{"video_id":"67000000-0000-0000-0000-0000000000AB","sound_id":"67000000-0000-0000-0000-000000000001","take_count":7}]""",
        )
        assertEquals(SoundTakeCount(UUID.fromString("67000000-0000-0000-0000-0000000000ab"), 7), rows.single())
    }

    @Test fun keysetCursorsMatchEachSortOrder() {
        val last = video(id = UUID.fromString("67000000-0000-0000-0000-0000000000AB"), likes = 7, createdAt = "2026-11-20T10:00:00.123456+00:00")
        val id = "67000000-0000-0000-0000-0000000000ab"
        assertEquals("like_count.lt.7,and(like_count.eq.7,id.lt.$id)", SoundPageText.cursor(last, SoundTakeOrder.TOP))
        assertEquals(
            "created_at.lt.2026-11-20T10:00:00.123456+00:00,and(created_at.eq.2026-11-20T10:00:00.123456+00:00,id.lt.$id)",
            SoundPageText.cursor(last, SoundTakeOrder.RECENT),
        )
    }

    @Test fun orderTitles() {
        assertEquals(listOf("Top", "Recent"), SoundTakeOrder.entries.map { it.title })
    }

    @Test fun thePageDescribesTheOriginalWhenTheViewerCanSeeIt() {
        val opened = video(extra = rhodes)
        val original = video(extra = rhodes)
        val takes = listOf(video(extra = rhodes))
        assertSame(original, SoundPageRules.reference(opened, original, takes))
        assertSame(opened, SoundPageRules.reference(opened, null, takes))
    }

    @Test fun aPostWithoutASetupBorrowsTheFirstTakeThatHasOne() {
        val opened = video(extra = ""","backing_enabled":true""")
        val bare = video()
        val playable = video(extra = rhodes)
        assertSame(playable, SoundPageRules.reference(opened, null, listOf(bare, playable)))
        assertSame(opened, SoundPageRules.reference(opened, null, listOf(bare)))
        assertSame(opened, SoundPageRules.reference(opened, null, emptyList()))
    }

    @Test fun titleFallsBackFromTheSetupToTheInstrumentColumnToSound() {
        assertEquals("Rhodes EP", SoundPageRules.title(video(extra = rhodes)))
        // An unplayable setup decodes to none, so the post's instrument column names the sound.
        assertEquals("808 kit", SoundPageRules.title(video(extra = ""","instrument":"808 kit","sound_setup":{"version":9}""")))
        assertEquals("Sound", SoundPageRules.title(video()))
    }

    @Test fun savedNameCreditsTheCreator() {
        assertEquals("Rhodes by @ana", SoundPageRules.savedName("Rhodes", "ana"))
        assertEquals("Rhodes", SoundPageRules.savedName("Rhodes", null))
    }

    @Test fun tileLabels() {
        val take = video(likes = 3, extra = ""","username":"ana"""")
        assertEquals("Take by @ana, 3 likes, Take", SoundPageRules.tileLabel(take, isOriginal = false))
        assertEquals("Original by @ana, 3 likes, Take", SoundPageRules.tileLabel(take, isOriginal = true))
        assertEquals("Take by @user, 1 like", SoundPageRules.tileLabel(video(likes = 1).copy(caption = ""), isOriginal = false))
        assertEquals("Take by @user, 0 likes", SoundPageRules.tileLabel(video().copy(caption = ""), isOriginal = false))
    }
}
