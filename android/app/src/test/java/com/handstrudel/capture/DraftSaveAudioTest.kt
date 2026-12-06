package com.handstrudel.capture

import android.provider.MediaStore
import com.handstrudel.capture.drafts.MediaStoreEntry
import com.handstrudel.capture.drafts.RecordingDraft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class DraftSaveAudioTest {
    private val utc = TimeZone.getTimeZone("UTC")
    // 2026-12-06 14:05:09 UTC.
    private val createdAt = 1_796_565_909_000L

    // Same expectations as iOS SocialTests.testDraftAudioFileNameUsesThePrivateNameOrTheRecordingTime.
    @Test fun nameIsThePrivateNameOrTheInstrumentAndRecordingTime() {
        assertEquals("Evening take.m4a", MediaStoreEntry.audioFileName("Evening take", "Piano", createdAt, utc))
        assertEquals("Piano take 2026-12-06 14.05.m4a", MediaStoreEntry.audioFileName(null, "Piano", createdAt, utc))
        assertEquals("HandStrudel take 2026-12-06 14.05.m4a", MediaStoreEntry.audioFileName(null, null, createdAt, utc))
        assertEquals("HandStrudel take 2026-12-06 23.05.m4a",
            MediaStoreEntry.audioFileName(null, null, createdAt, TimeZone.getTimeZone("GMT+09:00")))
    }

    @Test fun nameDropsWhatFilesCantHold() {
        assertEquals("AC DC live set.m4a", MediaStoreEntry.audioFileName("../AC/DC: live\u0000\t set", null, createdAt, utc))
        assertEquals("Bass Synth take 2026-12-06 14.05.m4a", MediaStoreEntry.audioFileName(" / : ", "Bass/Synth", createdAt, utc))
        assertEquals("HandStrudel take 2026-12-06 14.05.m4a", MediaStoreEntry.audioFileName("   ", "\n", createdAt, utc))
        assertNull(MediaStoreEntry.safeFileStem("..."))
        assertNull(MediaStoreEntry.safeFileStem(null))
    }

    @Test fun androidAlsoDropsCharactersFatVolumesReject() {
        assertEquals("riff v2.m4a", MediaStoreEntry.audioFileName("riff\t\"v2\"?<>|*", null, createdAt, utc))
        assertEquals("a b.m4a", MediaStoreEntry.audioFileName("a\u00A0\n\nb", null, createdAt, utc))
    }

    @Test fun longNameKeepsTheTitleLimitWithoutSplittingAnEmoji() {
        assertEquals("a".repeat(RecordingDraft.TITLE_LIMIT) + ".m4a",
            MediaStoreEntry.audioFileName("a".repeat(200), null, createdAt, utc))
        val stem = MediaStoreEntry.audioFileName("x".repeat(59) + "🎹🎹", null, createdAt, utc).removeSuffix(".m4a")
        assertEquals("x".repeat(59) + "🎹", stem)
        assertFalse(Character.isHighSurrogate(stem.last()))
    }

    @Test fun audioGoesToMusicHandStrudelAsM4A() {
        val entry = MediaStoreEntry.audio("x.m4a")
        assertEquals(MediaStoreEntry.Collection.AUDIO, entry.collection)
        assertEquals("Music/HandStrudel", entry.relativePath)
        assertEquals("audio/mp4", entry.mimeType)
    }

    @Test fun videoKeepsItsGalleryValues() {
        val entry = MediaStoreEntry.video("HandStrudel-1.mp4")
        assertEquals(MediaStoreEntry.Collection.VIDEO, entry.collection)
        assertEquals(
            mapOf(
                MediaStore.MediaColumns.DISPLAY_NAME to "HandStrudel-1.mp4",
                MediaStore.MediaColumns.MIME_TYPE to "video/mp4",
                MediaStore.MediaColumns.RELATIVE_PATH to "Movies/HandStrudel",
                MediaStore.MediaColumns.IS_PENDING to 1,
            ),
            entry.pendingValues(),
        )
    }

    @Test fun rowIsInsertedPendingAndPublishedAfterwards() {
        val values = MediaStoreEntry.audio("x.m4a").pendingValues()
        assertEquals("_display_name", MediaStore.MediaColumns.DISPLAY_NAME)
        assertEquals("x.m4a", values[MediaStore.MediaColumns.DISPLAY_NAME])
        assertEquals("audio/mp4", values[MediaStore.MediaColumns.MIME_TYPE])
        assertEquals("Music/HandStrudel", values[MediaStore.MediaColumns.RELATIVE_PATH])
        assertEquals(1, values[MediaStore.MediaColumns.IS_PENDING])
        assertEquals(mapOf(MediaStore.MediaColumns.IS_PENDING to 0), MediaStoreEntry.publishedValues())
        assertTrue(values.values.all { it is String || it is Int })
    }
}
